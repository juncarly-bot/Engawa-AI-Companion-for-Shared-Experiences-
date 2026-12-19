package dev.engawa.episodic;

import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 10: runs the portable episodic memory engine suite (layers, hot/cold gzip chunks, rehydration, salient
 * numbers/kanji/counters/negation, provenance, correction/retraction, slot protection, cascade delete, mention
 * control, spontaneous recall, snapshot export/restore) against the in-memory store inside the Android JVM test suite.
 * The same engine runs over AndroidSqliteStore on the Android 15 emulator instrumentation suite.
 */
public class EpisodicEngineJVMTest {
    private static TestSuite.StoreFactory memory() { return name -> new InMemoryStore(); }

    @Test public void jsonAndTokens() { TestSuite.testJsonAndTokens(); }

    @Test public void hierarchyTransient() { TestSuite.testHierarchyTransient(memory(), "memory"); }

    @Test public void salientNumbersAndCounters() { TestSuite.testSalientNumbers(memory(), "memory"); }

    @Test public void consolidationGuards() { TestSuite.testConsolidation(memory(), "memory"); }

    @Test public void slotUpdatesAndCorrection() { TestSuite.testSlotsAndCorrection(memory(), "memory"); }

    @Test public void predictionsAndPromises() { TestSuite.testPredictionsAndPromises(memory(), "memory"); }

    @Test public void relationshipAndMentionControl() { TestSuite.testRelationshipAndMentions(memory(), "memory"); }

    @Test public void spontaneousRecallAndGuards() { TestSuite.testSpontaneousAndGuards(memory(), "memory"); }

    @Test public void deleteColdHotAndErasure() throws Exception { TestSuite.testDeleteAndErasure(memory(), "memory"); }

    @Test public void tieringRehydrationAndRestart() { TestSuite.testTieringRehydration(memory(), "memory"); }

    @Test public void snapshotExportRestore() { TestSuite.testSnapshot(memory(), "memory"); }
}
