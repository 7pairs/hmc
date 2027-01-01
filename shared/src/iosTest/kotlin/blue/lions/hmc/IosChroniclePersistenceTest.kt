// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.uuid.Uuid
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory

class IosChroniclePersistenceTest {
    @Test
    fun migratesVersionTenWithoutChangingHistoryStandingsOrCsv() =
        exercise { migratesVersionTenWithoutChangingHistoryStandingsOrCsv() }

    @Test
    fun reconcilesPenaltiesAndRollsBackChangesToPlayersAndPenalties() =
        exercise { reconcilesPenaltiesAndRollsBackChangesToPlayersAndPenalties() }

    @Test
    fun registersNpmInNewDatabases() = exercise { registersNpmInNewDatabases() }

    @Test
    fun addsNpmWhenMigratingVersionsNineAndEight() =
        exercise { addsNpmWhenMigratingVersionsNineAndEight() }

    @Test
    fun keepsBothUserRulesWhenReservingTheOfficialNpmName() =
        exercise { keepsBothUserRulesWhenReservingTheOfficialNpmName() }

    @Test
    fun usesNpmForTheFiveExamplesAndRestoresDeposits() =
        exercise { usesNpmForTheFiveExamplesAndRestoresDeposits() }

    @Test
    fun keepsNpmCalculationWhenCopyingAndEditingPlacementPoints() =
        exercise { keepsNpmCalculationWhenCopyingAndEditingPlacementPoints() }

    @Test
    fun keepsTheRecordedNpmVersionInCorrectionsStandingsAndCsv() =
        exercise { keepsTheRecordedNpmVersionInCorrectionsStandingsAndCsv() }

    @Test
    fun registersRmuInNewDatabases() = exercise { registersRmuInNewDatabases() }

    @Test
    fun addsRmuWhenMigratingVersionsEightAndSeven() = exercise { addsRmuWhenMigratingVersionsEightAndSeven() }

    @Test
    fun keepsUserRuleVersionsWhenReservingTheOfficialRmuName() =
        exercise { keepsUserRuleVersionsWhenReservingTheOfficialRmuName() }

    @Test
    fun usesRmuPresetForTheSixExamplesAndRestoresTheRecordedVersion() =
        exercise { usesRmuPresetForTheSixExamplesAndRestoresTheRecordedVersion() }

    @Test
    fun copiesRmuWithItsCalculationAndPlacementPoints() = exercise { copiesRmuWithItsCalculationAndPlacementPoints() }

    @Test
    fun registersMuLeagueInNewDatabases() = exercise { registersMuLeagueInNewDatabases() }

    @Test
    fun addsMuLeagueWhenMigratingVersionSeven() = exercise { addsMuLeagueWhenMigratingVersionSeven() }

    @Test
    fun keepsUserRuleVersionsWhenReservingTheOfficialMuLeagueName() =
        exercise { keepsUserRuleVersionsWhenReservingTheOfficialMuLeagueName() }

    @Test
    fun restoresSavedMuLeagueDepositsAndResultsAfterReopening() =
        exercise { restoresSavedMuLeagueDepositsAndResultsAfterReopening() }

    @Test
    fun copiesMuLeagueWithItsCalculationAndPlacementPoints() =
        exercise { copiesMuLeagueWithItsCalculationAndPlacementPoints() }

    @Test
    fun addsWrcWhenOpeningVersionFiveWithoutANameCollision() = exercise { addsWrcWhenOpeningVersionFiveWithoutANameCollision() }

    @Test
    fun migratesVersionFiveAndReservesTheOfficialWrcName() = exercise { migratesVersionFiveAndReservesTheOfficialWrcName() }

    @Test
    fun keepsWrcCalculationWhenCopyingAndEditingUserRules() =
        exercise { keepsWrcCalculationWhenCopyingAndEditingUserRules() }

    @Test
    fun usesRecordedRulesForWrcStandingsCorrectionsAndCsvAfterReopening() =
        exercise { usesRecordedRulesForWrcStandingsCorrectionsAndCsvAfterReopening() }

    @Test
    fun preservesLeagueHistoryAndStandingsWhenMigratingFromVersionOne() = exercise { migratesTheVersionOneRecordsWithoutChangingTheirHistory() }

    @Test
    fun keepsExistingMatchesAndCorrectedResultsAcrossRulesAfterMigratingFromVersionTwo() = exercise { migratesVersionTwoThenPreservesMixedRuleResults() }

    @Test
    fun migratesVersionFourRulesAndKeepsTheirReferences() = exercise { migratesVersionFourRulesAndKeepsTheirReferences() }

    @Test
    fun userRuleEditsKeepSavedVersionsAndRejectStaleWrites() = exercise { userRuleEditsKeepSavedVersionsAndRejectStaleWrites() }

    @Test
    fun switchesBetweenOrdinaryCalculationsAndRejectsPresetOnlyEdits() =
        exercise { switchesBetweenOrdinaryCalculationsAndRejectsPresetOnlyEdits() }

    @Test
    fun copiesPresetOnlyWhenSavedThroughRuleManagement() = exercise { copiesPresetOnlyWhenSavedThroughRuleManagement() }

    @Test
    fun addsMLeagueVersionTwoWithoutChangingExistingPinnedVersions() = exercise { addsMLeagueVersionTwoWithoutChangingExistingPinnedVersions() }

    @Test
    fun restoresMLeagueTiesAndSettledScoresAfterReopening() = exercise { restoresMLeagueTiesAndSettledScoresAfterReopening() }

    @Test
    fun detectsPlayedAtConflictsAndRollsBackAFailedScoreAndDateCorrection() =
        exercise { comparesPlayedAtAndRollsBackACombinedCorrection() }

    @Test
    fun preservesPlayersLeagueMembershipAndSavedMatchesAfterReopening() = exercise { roundTrip() }

    @Test
    fun rollsBackIncompleteSavesAndResolvesConcurrentWritesByMatchId() = exercise { atomicityAndParallelSaves() }

    @Test
    fun loadsHistoryForTheRequestedLeagueWithSavedMatchDataAndCurrentPlayerNames() = exercise { matchesForHistory() }

    @Test
    fun standingsUseEachSavedRuleAndOnlyTheRequestedLeague() = exercise {
        standingsUseEachSavedRuleAndOnlyTheRequestedLeague()
    }

    @Test
    fun correctingASeatTransfersItsPointsAndAppearanceAfterReopening() = exercise {
        correctingASeatTransfersItsPointsAndAppearanceAfterReopening()
    }

    @Test
    fun keepsOneWinningConcurrentCorrectionAndTheSavedRuleAfterReopening() = exercise { correctionRoundTripAndConcurrentUpdates() }

    @Test
    fun retriesARolledBackCorrectionAndRecognizesACommitWhenItsResultIsLost() = exercise { correctionReconcilesBeforeAndAfterCommit() }

    @Test
    fun changesOnlyTheRuleAndDetectsAConflictWithAThirdRule() = exercise {
        correctsTheRuleAloneAndDetectsAThirdRuleAsAConflict()
    }

    @Test
    fun deletesOnlyTheRequestedDuplicateAndPreservesOtherLeagues() = exercise {
        deletesOnlyTheRequestedDuplicateAndUpdatesLeagueCounts()
    }

    @Test
    fun refusesToDeleteARecordChangedAfterConfirmation() = exercise {
        refusesDeletionAfterAnySingleFieldOfTheConfirmedRecordChanges()
    }

    @Test
    fun rollsBackInterruptedDeletionAndReconcilesLostCommitResults() = exercise {
        rollsBackDeletionAndRecognizesACommitWhenItsResultIsLost()
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun exercise(test: suspend ChroniclePersistenceChecks.() -> Unit) = runBlocking {
        val directory = NSTemporaryDirectory() + "chronicle-test-" + Uuid.random()
        val files = NSFileManager.defaultManager
        check(files.createDirectoryAtPath(directory, withIntermediateDirectories = false, attributes = null, error = null))
        try {
            val path = "$directory/$CHRONICLE_FILENAME"
            ChroniclePersistenceChecks(path) { openIosChronicle(path) }.test()
        } finally {
            files.removeItemAtPath(directory, error = null)
        }
    }
}
