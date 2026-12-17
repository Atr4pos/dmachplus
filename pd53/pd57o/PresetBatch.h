#pragma once

#include <string>
#include <vector>
#include <z_libpd.h>

// Finish JNI and buffer work before taking the same lock as libpd_process_float.
// libpd_list/float/bang would take it again. Dispatch their Pd equivalents here.
inline bool commitPreset(const std::vector<std::string> &names,
                         const std::vector<int> &sizes, const std::vector<float> &values, bool edit = false) {
    if (names.size() != sizes.size() || names.empty()) return false;
    size_t total = 0;
    for (int size : sizes) {
        if (size < -1) return false;
        size_t count = size == -1 ? 1 : size;
        if (count > values.size() - total) return false;
        total += count;
    }
    if (total != values.size()) return false;
    std::vector<t_atom> atoms(total);
    for (size_t i = 0; i < total; ++i) libpd_set_float(&atoms[i], values[i]);
    std::vector<t_pd *> targets(names.size());
    t_pd *performance = nullptr;
    sys_lock();
    for (size_t i = 0; i < names.size(); ++i) {
        targets[i] = gensym(names[i].c_str())->s_thing;
        if (!targets[i]) {
            sys_unlock();
            return false;
        }
        if (!edit && !performance && names[i] == "dmach-performance") performance = targets[i];
    }
    // Bracket only validated batches. MODAL must compare the old tap with the
    // final tempo, Tune and routes, even though no DSP runs between messages.
    t_atom recall[2];
    libpd_set_float(recall, 45);
    libpd_set_float(recall + 1, 1);
    if (performance) pd_list(performance, &s_list, 2, recall);
    size_t offset = 0;
    for (size_t i = 0; i < names.size(); ++i) {
        if (sizes[i] == 0) {
            pd_bang(targets[i]);
        } else if (sizes[i] == -1) {
            pd_float(targets[i], values[offset++]);
        } else {
            pd_list(targets[i], &s_list, sizes[i], atoms.data() + offset);
            offset += sizes[i];
        }
    }
    if (performance) {
        libpd_set_float(recall + 1, 0);
        pd_list(performance, &s_list, 2, recall);
    }
    sys_unlock();
    return true;
}
