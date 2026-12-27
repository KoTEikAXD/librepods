// SPDX-License-Identifier: MIT
/*
MIT License

Copyright (c) 2026 NTPods contributors
Copyright (c) 2026 LibrePods contributors

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
THE SOFTWARE.
*/
#include "psy_data.h"
#include "qc_data.h"

// After quantization a lone +/-1 can overshoot the original tone. Adjust
// only its eight-bit gain, leaving section sizes and bit allocation intact.
static inline void limitQuietGain(const PSY_OUT_CHANNEL *psy, QC_OUT_CHANNEL *qc) {
    if (qc->sectionData.noiseNrgBits) return;
    INT band = -1;
    FIXP_DBL runnerUp = MINVAL_DBL;
    for (INT i = 0; i < psy->maxSfbPerGroup; ++i) {
        if (qc->sfbEnergy[i] || psy->isBook[i]) return;
        if (qc->maxValueInSfb[i]) {
            if (band >= 0 || qc->maxValueInSfb[i] != 1) return;
            band = i;
        } else {
            runnerUp = fixMax(runnerUp, qc->sfbEnergyLdData[i]);
        }
    }
    if (band < 0) return;
    const FIXP_DBL energy = qc->sfbEnergyLdData[band];
    if (energy <= FL2FXCONST_DBL(-45.0f / 64) || energy >= 0 ||
        runnerUp > energy - FL2FXCONST_DBL(1.0f / 64)) return;
    INT lines = 0;
    for (INT i = psy->sfbOffsets[band]; i < psy->sfbOffsets[band + 1]; ++i)
        lines += qc->quantSpec[i] != 0;
    if (lines != 1) return;

    // A unit coefficient reconstructs power 2^((globalGain - scf)/2).
    const INT gain = ((energy + (1 << 23)) >> 24) + qc->scf[band];
    if (qc->globalGain <= gain + 1) return;
    const INT encoded = gain - qc->scf[qc->sectionData.firstScf] +
                        100 - 4 * (LOG_NORM_PCM - psy->mdctScale);
    if ((UINT)encoded <= 255) qc->globalGain = gain;
}
