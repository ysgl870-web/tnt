package moe.ono.hooks.base.api;

import static moe.ono.constants.Constants.MethodCacheKey_AIOParam;
import static moe.ono.hooks._core.factory.HookItemFactory.getItem;
import static moe.ono.hooks.message.SessionUtils.getCurrentChatTypeByAIOContact;
import static moe.ono.hooks.message.SessionUtils.getCurrentPeerIDByAIOContact;

import android.os.Bundle;

import androidx.annotation.NonNull;

import com.github.kyuubiran.ezxhelper.utils.Log;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import moe.ono.config.ONOConf;
import moe.ono.dexkit.TargetManager;
import moe.ono.hooks._base.ApiHookItem;
import moe.ono.hooks._core.annotation.HookItem;
import moe.ono.hooks.item.chat.ChatScrollMemory;
import moe.ono.hooks.item.chat.QQBubbleRedirect;
import moe.ono.reflex.XField;
import moe.ono.util.Initiator;
import moe.ono.util.Logger;
import moe.ono.util.Session;

@HookItem(path = "API/获取Session")
public class QQUpdateSession extends ApiHookItem {

    private void update(ClassLoader classLoader) {
        hookBefore(TargetManager.requireMethod(MethodCacheKey_AIOParam), param -> {
            Logger.d("on QQUpdateSession");

            Bundle bundle = (Bundle) param.args[0];
            Object cAIOParam = bundle.getParcelable("aio_param");

            Object AIOSession = XField.obj(cAIOParam).type(Initiator.loadClass("com.tencent.aio.data.AIOSession")).get();
            Object AIOContact = XField.obj(AIOSession).type(Initiator.loadClass("com.tencent.aio.data.AIOContact")).get();

            String cPeerUID = getCurrentPeerIDByAIOContact(AIOContact);
            int cChatType = getCurrentChatTypeByAIOContact(AIOContact);

            new Thread(() -> {
                int seq0 = ONOConf.getInt("ChatScrollMemory", cPeerUID, -1);
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
                int seq = ONOConf.getInt("ChatScrollMemory", cPeerUID, -1);
                Logger.d("seq: " + seq0 + "::" + seq);

                ChatScrollMemory.createGrayTip(seq0, seq, cPeerUID, cChatType);
            }).start();


            Session.setCurrentPeerID(cPeerUID);
            Session.setCurrentChatType(cChatType);
            // -------------------------------------------

            QQBubbleRedirect.invokeGetAioVasMsgData();

//            ChatScrollMemory.createGrayTip();
        });
    }

    /**
     * Session tracking that does not depend on the DexKit cache.
     *
     * The AIOParam hook needs the user to run the target search first; until then Session stays
     * empty and panels that send messages (emoji, repeat, link tools) report "no chat". AIOContact
     * is constructed for every conversation the kernel opens, so hooking its constructor keeps
     * Session current regardless of that cache.
     */
    private void trackContactClass() {
        try {
            Class<?> cls = Initiator.loadClass("com.tencent.aio.data.AIOContact");
            XposedBridge.hookAllConstructors(cls, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object contact = param.thisObject;
                    if (contact == null) return;
                    Integer chatType = null;
                    String peerUid = null;
                    try {
                        Object rawType = XField.obj(contact).name("d").type(int.class).strict(true).get();
                        if (rawType instanceof Integer) chatType = (Integer) rawType;
                        Object rawUid = XField.obj(contact).name("e").type(String.class).strict(true).get();
                        if (rawUid instanceof String) peerUid = (String) rawUid;
                    } catch (Throwable ignored) {
                        try {
                            Object rawType = XField.obj(contact).name("e").type(int.class).strict(true).get();
                            if (rawType instanceof Integer) chatType = (Integer) rawType;
                            Object rawUid = XField.obj(contact).name("f").type(String.class).strict(true).get();
                            if (rawUid instanceof String) peerUid = (String) rawUid;
                        } catch (Throwable ignored2) {
                            return;
                        }
                    }
                    if (peerUid == null || peerUid.trim().isEmpty() || chatType == null) return;
                    if (peerUid.equals(Session.cPeerUID) && chatType == Session.cChatType) return;
                    Session.setCurrentPeerID(peerUid);
                    Session.setCurrentChatType(chatType);
                }
            });
            Logger.d("TNT session: AIOContact tracking installed");
        } catch (Throwable error) {
            Logger.w("TNT session: AIOContact tracking skipped: " + error);
        }
    }

    @Override
    public void entry(@NonNull ClassLoader classLoader) throws Throwable {
        trackContactClass();
        update(classLoader);
    }
}