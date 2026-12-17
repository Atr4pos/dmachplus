package atrapos.dmach.playback

import com.google.common.truth.Truth.assertThat
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.junit.Test

class BassPatchTests {

    @Test
    fun generatedSoundArchivePreservesUnmodifiedOriginalAbstractions() {
        val originals = mapOf(
            "808_state.pd" to "2280f0dbfdab7e2c28f2064b93208ca2050104f0db32d1053fe3898d845b84c3",
            "blocksize_in_ms.pd" to "e74ce83b4c016731f3671b1d3cddc479986a65e8c473d03c0b6010935ffbac8c",
            "linear_pan~.pd" to "15832ded7d2dfa9c52567103cad3d0b53c1b2bd6ba5b92bdafd423f0185e61da",
            "pan_core~.pd" to "228f67f959decd8be7ff51a9f9ca3856550d29ec95b90eda57e0d0edd14cd14f"
        )
        ZipFile("build/generated/pureData/res/raw/dmach.zip").use { generated ->
            for ((name, expected) in originals) {
                val bytes = generated.getInputStream(generated.getEntry(name)).use { it.readBytes() }
                assertThat(MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()).isEqualTo(expected)
            }
            for (name in listOf(
                "dmach.pd", "sequencer.pd", "perk-bassdrum.pd", "perk-lowtom.pd",
                "perk-snare.pd", "perk-clap.pd", "perk-cowbell.pd", "perk-hihat.pd",
                "perk-bass-synth.pd", "dmach-bass-voice.pd", "dmach-bass-tables.pd",
                "dmach-bass-output.pd", "dmach-stereo-balance~.pd", "dmach-polyvoice.pd",
                "dmach-export-tail.pd", "dmach-send.pd", "dmach-gain-ramp.pd"
            )) {
                val overlay = generated.getInputStream(generated.getEntry(name)).use { it.readBytes() }
                assertThat(overlay).isEqualTo(java.io.File("src/main/pd/$name").readBytes())
            }
        }
    }

    @Test
    fun drumStateGatesOnlyTheLegacyListUpdates() {
        ZipFile("build/generated/pureData/res/raw/dmach.zip").use { archive ->
            for (voice in listOf("bassdrum", "snare", "clap", "lowtom", "cowbell", "hihat")) {
                val entry = archive.getEntry("perk-$voice.pd")
                val patch = archive.getInputStream(entry).bufferedReader().use { it.readText() }
                val graph = patch.substringAfter("list-functions 0;").substringBefore("pd list-functions;")
                val objects = mutableListOf<String>()
                val connections = mutableListOf<String>()
                var depth = 0
                for (line in graph.lineSequence()) {
                    if (line.startsWith("#N canvas")) depth++
                    if (line.startsWith("#X restore")) depth--
                    if (depth != 0 || !line.startsWith("#X ")) continue
                    if (line.startsWith("#X connect")) connections.add(line) else objects.add(line)
                }
                assertThat(objects[6]).endsWith(" r \\\$0-values;")
                assertThat(objects[9]).endsWith(" swap;")
                assertThat(objects[69]).endsWith(" spigot 1;")
                assertThat(objects[70]).endsWith(" loadbang;")
                assertThat(objects[71]).endsWith(" f \\\$2;")
                assertThat(objects[72]).endsWith(" == 0;")
                val updates = connections.filter { it.startsWith("#X connect 6 ") }
                assertThat(updates).containsExactly("#X connect 6 0 69 0;")
                assertThat(connections).containsAtLeast(
                    "#X connect 69 0 9 0;",
                    "#X connect 70 0 71 0;",
                    "#X connect 71 0 72 0;",
                    "#X connect 72 0 69 1;"
                )
            }
        }
    }

    @Test
    fun bassHasItsOwnClockedVoiceAndPanIntoTheExistingStereoMixer() {
        val (patch, step) = ZipFile("build/generated/pureData/res/raw/dmach.zip").use { archive ->
            fun read(name: String): String {
                val entry = archive.getEntry(name)
                return archive.getInputStream(entry).bufferedReader().use { it.readText() }
            }
            val receivers = Regex(""" (?:r|receive) (?:bas|beat|dmach-hit-6);""")
            val bindings = archive.entries().asSequence().filter { it.name.endsWith(".pd") }.flatMap { entry ->
                receivers.findAll(read(entry.name)).map { entry.name + it.value }
            }.toList()
            assertThat(bindings).containsExactly("dmach.pd r bas;", "dmach.pd r beat;")
            assertThat(read("dmach-performance.pd")).contains(" r stop;")
            read("dmach.pd") to read("dmach-step.pd")
        }
        // A subpatch occupies one object in the parent and has its own connection indices.
        var depth = 0
        val main = patch.lineSequence().filter { line ->
            if (line.startsWith("#N canvas ")) depth++
            if (line.startsWith("#X restore ")) depth--
            depth == 1
        }.joinToString("\n")
        val objects = Regex("#X (?:obj|msg|restore) [^;]+;").findAll(main).map { it.value }.toList()
        val connections = Regex("#X connect (\\d+) (\\d+) (\\d+) (\\d+);")
            .findAll(main).map { it.groupValues.drop(1).map(String::toInt) }.toSet()
        fun objectAt(name: String): Int = objects.indexOfFirst { it.endsWith(" $name;") }.also {
            assertThat(it).isAtLeast(0)
        }
        fun connected(from: Int, outlet: Int, to: Int, inlet: Int) {
            assertThat(connections).contains(listOf(from, outlet, to, inlet))
        }
        for (connection in connections) {
            assertThat(connection[0]).isLessThan(objects.size)
            assertThat(connection[2]).isLessThan(objects.size)
        }
        val sequencers = objects.indices.filter { " sequencer " in objects[it] }
        assertThat(sequencers).hasSize(3)
        // The second argument disables legacy SSSAD list rebuilding in the Android patch.
        for (voice in listOf("bassdrum", "snare", "clap", "lowtom", "cowbell", "hihat")) {
            assertThat(objects.count { it.endsWith(" perk-$voice 0 1;") }).isEqualTo(1)
        }
        val bassSequencer = sequencers.last()
        val bassStep = objectAt("dmach-step 6")
        assertThat(connections.none { it[0] == bassStep }).isTrue()
        // Stop uses command 9. Only the explicit preset rewind sends beat -1.
        val rewind = objectAt("-1")
        val sources = connections.filter { it[2] == rewind }.map { it[0] }
        assertThat(sources).hasSize(1)
        connected(objectAt("r dmach-rewind"), 0, sources.single(), 0)
        val bassVoice = objectAt("perk-bass-synth")
        val bassPan = objectAt("dmach-stereo-balance~")
        val bassLevel = objects.indices.single {
            objects[it].endsWith(" *~ 0.7;") && listOf(bassVoice, 0, it, 0) in connections
        }
        assertThat(objects.none { it.endsWith(" dmach-step-gain~ bas;") }).isTrue()
        val bassSend = objectAt("dmach-send bas")
        val bassLeft = objects.indices.first {
            objects[it].endsWith(" throw~ left;") &&
                listOf(bassSend, 0, it, 0) in connections
        }
        val bassRight = objects.indices.first {
            objects[it].endsWith(" throw~ right;") &&
                listOf(bassSend, 1, it, 0) in connections
        }
        // The export limit must intercept each metro tick before the step counter.
        val metro = objectAt("metro 250")
        val tail = objectAt("dmach-export-tail")
        connected(metro, 0, tail, 0)
        assertThat(connections.count { it.first() == metro }).isEqualTo(1)
        val stepCounter = objects.indices.single { objects[it].split(' ').drop(4) == listOf("f;") }
        connected(tail, 0, stepCounter, 0)
        // The scheduled beat now carries its original swing timing into command 19.
        val timedBeat = objectAt("pack f f f")
        connected(objectAt("r beat"), 0, timedBeat, 0)
        val delayed = objectAt("pipe f f f 0")
        connected(delayed, 1, timedBeat, 1)
        connected(delayed, 2, timedBeat, 2)
        connected(objectAt("/"), 0, delayed, 2)
        connected(timedBeat, 0, objectAt("list prepend 19"), 0)
        connected(objectAt("list prepend 19"), 0, objectAt("s dmach-performance"), 0)
        assertThat(objects[bassSequencer]).endsWith(" sequencer 6 7 8;")
        connected(objectAt("route 0 1 2"), 2, bassSequencer, 0)
        connected(bassSequencer, 0, objectAt("dmach-step 6"), 0)
        connected(objectAt("r bas"), 0, bassVoice, 0)
        val stepObjects = Regex("#X (?:obj|msg) [^;]+;").findAll(step).map { it.value }.toList()
        fun stepConnection(from: String, outlet: Int, to: String) {
            val source = stepObjects.indexOfFirst { it.endsWith(" $from;") }
            val target = stepObjects.indexOfFirst { it.endsWith(" $to;") }
            assertThat(step).contains("#X connect $source $outlet $target 0;")
        }
        stepConnection("inlet", 0, "t b b")
        stepConnection("t b b", 1, "f \\\$1")
        stepConnection("f \\\$1", 0, "list prepend 20")
        stepConnection("list prepend 20", 0, "s dmach-performance")
        connected(objectAt("r basp"), 0, bassPan, 2)
        connected(bassVoice, 0, bassLevel, 0)
        connected(bassLevel, 0, bassPan, 0)
        val rightLevel = objects.indices.single {
            objects[it].endsWith(" *~ 0.7;") && listOf(bassVoice, 1, it, 0) in connections
        }
        connected(bassVoice, 1, rightLevel, 0)
        connected(rightLevel, 0, bassPan, 1)
        connected(bassPan, 0, bassSend, 0)
        connected(bassPan, 1, bassSend, 1)
        connected(bassSend, 0, bassLeft, 0)
        connected(bassSend, 1, bassRight, 0)
    }
}
