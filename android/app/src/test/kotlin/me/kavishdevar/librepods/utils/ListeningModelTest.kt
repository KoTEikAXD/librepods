/* SPDX-License-Identifier: GPL-3.0-or-later */
package me.kavishdevar.librepods.utils

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningModelTest {
    // Synthetic 24A446 offline replay. The recorded frequencies are rounded to five
    // decimals. Each decision was "heard" at a relative level of five or higher.
    private val samples = listOf(
        1000.0 to 60.0, 1000.0 to 50.0, 1000.0 to 40.0, 1000.0 to 30.0,
        1000.0 to 20.0, 1000.0 to 10.0, 1000.0 to 0.0, 2000.0 to 10.0,
        4000.0 to 0.0, 8000.0 to 10.0, 8000.0 to 0.0, 500.0 to 10.0,
        250.0 to 0.0, 250.0 to 10.0, 4408.07047 to 7.5, 2022.9461 to 5.0,
        2209.11172 to 0.0, 556.27991 to 5.0, 8000.0 to 5.0, 250.0 to 5.0,
        1170.86627 to 2.5, 627.64931 to 2.5, 5228.55333 to 2.5, 3000.0 to 2.5,
        1170.86627 to 6.5, 8000.0 to 1.0, 250.0 to 1.0, 5228.55333 to 6.5,
        3408.65901 to 6.5, 1851.29745 to 1.0, 4000.0 to 3.5, 6000.0 to 5.0,
        3000.0 to 9.5, 627.64931 to 3.5, 6000.0 to 1.0,
    ).map { (hz, level) -> ListeningSample(hz, level, level >= 5.0) }

    @Test fun predictiveMomentsMatchTheScalarSolverAcrossLevelsAndFrequencies() {
        val model = ListeningModel(samples)
        // Independently computed with hearing_estimator.predict on the rounded input above.
        fun check(hz: Double, level: Double, mean: Double, variance: Double, probability: Double) {
            val prediction = model.prediction(hz, level)
            assertEquals(mean, prediction.mean, 1e-8)
            assertEquals(variance, prediction.variance, 1e-8)
            assertEquals(probability, prediction.probability, 1e-10)
        }
        check(2000.0, -7.5, -15.786499152191343, 60.911704079619085, 0.040606796383654546)
        check(2000.0, 3.5, 0.03777298824977393, 22.335147758064295, 0.5030209722664369)
        check(2000.0, 82.5, 113.68481836050898, 2023.1818019367765, 0.9825483188196301)
        check(4500.0, 1.5, -4.595703015348867, 20.171056135951176, 0.17673080313082914)
    }

    @Test fun finalGridMatchesTheIndependentDenseProjectionOfAll35Trials() {
        val result = ListeningModel(samples).thresholds()
        assertEquals(listOf(250, 500, 1000, 2000, 3000, 4000, 6000, 8000), result.keys.toList())
        assertArrayEquals(
            doubleArrayOf(
                2.9976415045350806, 4.142277456733797, 4.80338812049454, 3.474648253175601,
                4.478603909819835, 4.853236068685884, 3.754424421570544, 2.895126037015208,
            ),
            result.values.toDoubleArray(), 1e-7,
        )
    }

    @Test fun syntheticEndpointPairsStayInsideTheSessionLimits() {
        val below = ListeningModel(listOf(
            ListeningSample(1000.0, -11.0, false), ListeningSample(1000.0, -10.0, true),
        ))
        val above = ListeningModel(listOf(
            ListeningSample(1000.0, 86.0, true), ListeningSample(1000.0, 85.0, false),
        ))
        assertEquals(-10.0, below.thresholds().getValue(1000), 0.0)
        assertEquals(85.0, above.thresholds().getValue(1000), 0.0)
    }

    @Test fun repeatedSamplesRemainSolvableAndInterferenceDoesNotChangeTheResponse() {
        val repeated = List(85) { ListeningSample(1000.0, 20.0, it % 2 == 0) }
        val plain = ListeningModel(repeated).prediction(1000.0, 20.0)
        val masked = ListeningModel(repeated.map { it.copy(interference = true) }).prediction(1000.0, 20.0)
        assertEquals(plain, masked)
        assertTrue(plain.variance >= 10.0 && plain.probability in 0.5..1.0)
    }

    @Test fun rejectsEmptyHistoryAndInvalidCoordinates() {
        assertThrows(IllegalArgumentException::class.java) { ListeningModel(emptyList()) }
        val model = ListeningModel(samples)
        for (invalid in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { model.prediction(invalid, 0.0) }
            assertThrows(IllegalArgumentException::class.java) {
                ListeningModel(listOf(ListeningSample(invalid, 0.0, true)))
            }
        }
        assertThrows(IllegalArgumentException::class.java) { model.prediction(1000.0, Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) {
            ListeningModel(listOf(ListeningSample(1000.0, Double.NEGATIVE_INFINITY, false)))
        }
    }
}
