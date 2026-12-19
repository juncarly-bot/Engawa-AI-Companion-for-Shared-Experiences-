package dev.muse.plus;

/** Lab diagnostics only. No dependency on WebpMascot, no frame scheduling. */
final class ProofPolicy {
 enum Verdict { ORIGINAL, STATIC_INSPECTION_ONLY, SKIP }
 static Verdict check(RuntimeBudget.Outputs state,boolean enabled,boolean registered,
                      boolean occluded,int width,int height,boolean approved){
  if(state.observationPaused())return Verdict.SKIP;
  if(!enabled||!registered||occluded||!approved||width!=512||height!=512
      ||state.conserveBattery()||state.tier()!=RuntimeBudget.Tier.FULL)return Verdict.ORIGINAL;
  return Verdict.STATIC_INSPECTION_ONLY;
 }
}
