package cloud.pcie.openaiq;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.view.View;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

/** Exercises the installed UI without saving settings or sending a user's conversation. */
final class ChatProviderAudit {
    private final Instrumentation test;

    ChatProviderAudit(Instrumentation test) { this.test = test; }

    private <T extends View> T field(Activity page, String name) {
        return page.findViewById(page.getResources().getIdentifier(name, "id", page.getPackageName()));
    }

    private void select(Spinner provider, int index) {
        test.runOnMainSync(() -> provider.setSelection(index));
        test.waitForIdleSync();
        android.os.SystemClock.sleep(250);
    }

    private static void check(boolean ok, String hint) {
        if (!ok) throw new AssertionError(hint);
    }

    void run(boolean requirePreset) {
        Activity page = test.startActivitySync(new Intent()
                .setClassName(test.getTargetContext(), "cloud.pcie.openaiq.SettingsActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            Spinner provider = field(page, "chatProvider");
            Switch same = field(page, "sameServiceSwitch");
            EditText token = field(page, "chatTokenInput");
            TextView note = field(page, "chatProviderNote");
            EditText shared = field(page, "sharedBaseUrlInput");
            EditText image = field(page, "imageBaseUrlInput");
            EditText chat = field(page, "chatBaseUrlInput");
            select(provider, 0);
            test.runOnMainSync(() -> {
                same.setChecked(true);
                shared.setText("https://custom.invalid");
            });
            select(provider, 1);
            check(provider.getSelectedItem().toString().contains("qwen3.8-flash"), "wrong model");
            check(!same.isShown() && !chat.isShown() && image.isShown(), "service sections");
            check(image.getText().toString().equals("https://custom.invalid"), "lost shared image URL");
            if (requirePreset) {
                check(note.getText().toString().contains("已配置"), "preset unavailable");
                check(!token.isShown() && token.length() == 0, "key must not enter form");
            }
            select(provider, 0);
            check(same.isChecked() && shared.isShown(), "shared mode lost");
            select(provider, 1);
            test.runOnMainSync(() -> image.setText("https://image.invalid"));
            select(provider, 0);
            check(!same.isChecked() && chat.isShown(), "expected independent services");
            check("https://custom.invalid".equals(chat.getText().toString()), "custom chat overwritten");
            check("https://image.invalid".equals(image.getText().toString()), "image change lost");
        } finally {
            test.runOnMainSync(page::finish);
        }
    }
}
