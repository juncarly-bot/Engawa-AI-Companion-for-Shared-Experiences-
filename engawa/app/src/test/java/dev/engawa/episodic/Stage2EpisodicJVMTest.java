package dev.engawa.episodic;

import org.junit.Test;

/**
 * Phase 11: Stage 2 episodic memory contract suite (24 tests from the research branch, adapted to run against the
 * portable InMemoryStore inside the Android JVM test task). The explicit 11 methods mirror EpisodicEngineJVMTest so
 * per-failure reporting stays visible in Gradle; Stage2ContractSuite keeps the remaining assertions shared.
 */
public class Stage2EpisodicJVMTest {
    private static Stage2ContractSuite.StoreFactory memory() { return name -> new InMemoryStore(); }

    @Test public void jsonAndTokens() { Stage2ContractSuite.testJsonAndTokens(); }

    @Test public void hierarchyTransient() { Stage2ContractSuite.testHierarchyTransient(memory(), "memory"); }

    @Test public void salientNumbersAndCounters() { Stage2ContractSuite.testSalientNumbers(memory(), "memory"); }

    @Test public void consolidationGuards() { Stage2ContractSuite.testConsolidation(memory(), "memory"); }

    @Test public void slotUpdatesAndCorrection() { Stage2ContractSuite.testSlotsAndCorrection(memory(), "memory"); }

    @Test public void predictionsAndPromises() { Stage2ContractSuite.testPredictionsAndPromises(memory(), "memory"); }

    @Test public void relationshipAndMentionControl() { Stage2ContractSuite.testRelationshipAndMentions(memory(), "memory"); }

    @Test public void spontaneousRecallAndGuards() { Stage2ContractSuite.testSpontaneousAndGuards(memory(), "memory"); }

    @Test public void deleteColdHotAndErasure() throws Exception { Stage2ContractSuite.testDeleteAndErasure(memory(), "memory"); }

    @Test public void tieringRehydrationAndRestart() { Stage2ContractSuite.testTieringRehydration(memory(), "memory"); }

    @Test public void snapshotExportRestore() { Stage2ContractSuite.testSnapshot(memory(), "memory"); }
}
