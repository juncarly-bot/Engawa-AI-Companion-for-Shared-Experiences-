package dev.muse.plus;
import static dev.muse.plus.ProofPolicy.Verdict.*;
class CheckPolicy {
 static RuntimeBudget.Inputs state(int thermal,boolean saving,boolean on,boolean pressure){
  return new RuntimeBudget.Inputs(thermal,saving,80,on,false,pressure);
 }
 static ProofPolicy.Verdict decision(RuntimeBudget.Outputs o){
  return ProofPolicy.check(o,true,true,false,512,512,true);
 }
 public static void main(String[] args){
  var budget=new RuntimeBudget();
  var full=budget.step(0,state(0,false,true,false));
  assert decision(full)==STATIC_INSPECTION_ONLY;
  assert ProofPolicy.check(full,false,true,false,512,512,true)==ORIGINAL;
  assert ProofPolicy.check(full,true,false,false,512,512,true)==ORIGINAL;
  assert ProofPolicy.check(full,true,true,true,512,512,true)==ORIGINAL;
  assert ProofPolicy.check(full,true,true,false,256,512,true)==ORIGINAL;
  assert ProofPolicy.check(full,true,true,false,512,512,false)==ORIGINAL;
  assert decision(budget.step(100,state(0,true,true,false)))==ORIGINAL;
  assert decision(budget.step(200,state(0,false,true,true)))==ORIGINAL;
  assert decision(budget.step(300,state(3,false,true,false)))==SKIP;
  assert decision(budget.step(400,state(0,false,true,false)))==SKIP;
  assert decision(budget.step(60401,state(0,false,true,false)))==STATIC_INSPECTION_ONLY;
  assert decision(budget.step(60500,state(0,false,false,false)))==SKIP;
  System.out.println("12 policy assertions passed");
 }
}
