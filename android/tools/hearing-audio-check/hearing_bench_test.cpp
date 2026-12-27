// SPDX-License-Identifier: GPL-3.0-or-later
// Exercise the private callback ordering without Android or a worker thread.
#include "encoder_interface.h"
#include "owned_fdk_encoder.h"
#include "seal_observer.h"
#include <algorithm>
#include <array>
#include <atomic>
#include <cassert>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <mutex>
#include <pthread.h>
#include <thread>

namespace {
struct AccessUnit {
    std::array<uint8_t, 321> data{};
    size_t size = 4;
};
struct {
    EldFdkEncoder* encoder = nullptr;
    EldFdkConfig config{};
    eld::EncoderStatus status{};
    std::array<int32_t, 960> pcm_q31{};
    size_t filled = 0;
    unsigned primer = 0;
    AccessUnit staged{{}, 0};
} state;
std::mutex mutex;
uint64_t now_us = 1000000;
uint64_t real_us() { return now_us; }
bool clock_pending() { return false; }
constexpr int ANDROID_LOG_INFO = 4;
void __android_log_write(int, const char*, const char*) { std::abort(); }
void __android_log_print(int, const char*, const char*, ...) { std::abort(); }

#include "hearing_bench.inc"

void frame(bool sent = true, bool eligible = true) {
    now_us += 10000;
    HearingTrial::select(state.pcm_q31.data(), eligible);
    HearingTrial::accepted(AccessUnit{}, sent);
    if (sent && eligible) state.status.continuity.last_media_us = now_us;
}

void tail(HearingTrial& trial) {
    HearingTrial::invalidate();
    state.status.continuity = {};
    state.status.continuity.last_media_us = now_us;
    state.filled = 0;
    trial.owner = 1;
    trial.deadline = now_us + 3500000;
    HearingTrial::current = &trial;
    for (int i=0; i<4; ++i) frame();
    assert(trial.next == 4 && HearingTrial::quiet == 4);
}
}

int main() {
    frame(true, false); // Primer.
    frame();
    frame();
    assert(HearingTrial::quiet == 2);
    for (int i=0; i<4; ++i) frame(false);
    assert(HearingTrial::quiet == 0);
    for (int i=0; i<6; ++i) frame();
    assert(HearingTrial::quiet == 6);
    now_us += 40001;
    frame();
    assert(HearingTrial::quiet == 1);

    {
        HearingTrial trial;
        tail(trial);
        assert(HearingTrial::request(2, nullptr, 0) == 0);
        now_us += 50000;
        assert(HearingTrial::request(1, nullptr, 0) == 4);
        assert(trial.end == 1);
    }
    {
        HearingTrial trial;
        tail(trial);
        now_us += 40000; // The next accepted block is still inside the 50 ms window.
        frame();
        assert(HearingTrial::request(1, nullptr, 0) == 5);
        assert(trial.end == 1);
    }
    {
        HearingTrial trial;
        tail(trial);
        frame(false);
        assert(trial.end == -3 && HearingTrial::quiet == 0);
    }
    {
        HearingTrial trial;
        tail(trial);
        now_us += 90000;
        frame();
        assert(trial.end == -5 && HearingTrial::current == nullptr);
        assert(HearingTrial::quiet == 1);
    }
    for (int fault=0; fault<5; ++fault) {
        HearingTrial trial;
        tail(trial);
        switch (fault) {
            case 0: state.filled = 1920; break;
            case 1: state.status.continuity.underflow_run = 1; break;
            case 2: now_us += 50001; break;
            case 3: --now_us; break;
            case 4: trial.deadline = now_us; break;
        }
        assert(HearingTrial::request(1, nullptr, 0) == -5);
        assert(trial.end == -5 && HearingTrial::quiet == 0);
    }
}
