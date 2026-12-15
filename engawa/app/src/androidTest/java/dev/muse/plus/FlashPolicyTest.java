package dev.muse.plus;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import static org.junit.Assert.*;

public class FlashPolicyTest {
    @Test public void visionRequiresSpecificOptInAndOnlineState(){
        var context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        Context sandbox=new ContextWrapper(context){
            @Override public SharedPreferences getSharedPreferences(String name,int mode){
                return context.getSharedPreferences("flash-test",mode);
            }
        };
        try(var store=new Store(sandbox,"flash-test.db")){
            var p=store.prefs;
            p.edit().clear().putString("mode","cloud").putString("provider","deepseek")
                    .putBoolean("cloudVision",true).putBoolean("shareContext",true).commit();
            assertTrue(Ai.flash(store));
            assertFalse(Ai.cloudImage(store));
            p.edit().putBoolean("deepseekImages",true).apply();
            assertTrue(Ai.cloudImage(store));
            p.edit().putBoolean("offline",true).apply();
            assertFalse(Ai.cloudImage(store));
            p.edit().putBoolean("offline",false).putBoolean("shareContext",false).apply();
            assertFalse(Ai.cloudImage(store));
            var budget=new UsageBudget(store);
            p.edit().putInt("dailyBudgetCents",1).putInt("monthlyBudgetCents",1).apply();
            assertFalse(budget.reserve(100000,0,true));
            assertTrue(budget.reserve(20000,100,true));
            assertFalse(new UsageBudget(store).reserve(20000,100,true));
            budget.settle(new long[]{1000,50,1000},false);
            assertEquals(66,p.getLong("usageDaily",-1));
            assertTrue(budget.reserve(20000,100,true));
            budget.settle(null,true);
            assertEquals(66,p.getLong("usageMonthly",-1));
            assertFalse(ScreenAccess.safeLabel("購入する"));
            assertFalse(ScreenAccess.safeLabel("送信"));
            assertTrue(ScreenAccess.safeLabel("次のページ"));
        }finally{context.deleteSharedPreferences("flash-test");}
    }
}
