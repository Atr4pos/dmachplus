#pragma once
#include <cstdint>

// Eight six-bit lane positions. A global step of -1 clears the display.
void publishRatchetHit(int channel);
void publishPlayhead(int globalStep, uint64_t lanes, uint8_t hits = 0, uint8_t boundaryRepeats = 0,
                     double durationMs = 0.);
