package dev.muse.plus;
import org.junit.Test;
import static org.junit.Assert.*;

public class PhoneRequestTest {
    @Test public void explicitTurns(){
        assertEquals(new PhoneRequest("launch","YouTube"),PhoneRequest.parse("イタコさん、YouTubeを開いてください"));
        assertEquals(new PhoneRequest("search","中国語"),PhoneRequest.parse("中国語を検索して"));
        assertEquals(new PhoneRequest("scroll","up"),PhoneRequest.parse("下にスクロールして"));
        assertEquals(new PhoneRequest("select","送信"),PhoneRequest.parse("「送信」を押して"));
        assertEquals("一時停止",PhoneRequest.parse("動画を止めて").arg());
        assertEquals("back",PhoneRequest.parse("前の画面に戻って").tool());
    }
    @Test public void notRequests(){
        for(String s:new String[]{"戻ってほしくない","再生しないで","「削除を押して」と出た","YouTubeを開いて、購入を押して","スクロールの方法は？"})
            assertNull(s,PhoneRequest.parse(s));
    }
    @Test public void privateScreens(){
        assertFalse(Rules.permittedPackage("dev.browser","*","dev.browser"));
        assertFalse(Rules.permittedPackage("dev.authenticator","*",""));
        assertFalse(Rules.permittedPackage("com.android.settings","*",""));
        assertTrue(Rules.permittedPackage("dev.reader","*",""));
        assertTrue(Rules.confidential("本人確認コード 123456"));
        assertFalse(Rules.confidential("ガウスの法則"));
    }
}
