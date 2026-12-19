package org.tvp.nativehost;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.text.InputType;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;

import com.core.engine.EngineThemeColors;
import com.core.engine.EngineUiText;
import com.core.engine.R;

import org.tvp.kirikiri2.KrDialogStyle;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** Per-Activity JNI requests. Only the UI thread mutates the pending set or calls Result. */
final class NativeHostUi {
    interface Result {
        void complete(long generation, long request, int kind, int code, String text);
    }

    // Matches cpp/environ/common/HostUiRequests.h.
    private static final int INPUT = 0;
    private static final int MESSAGE = 1;
    private static final int MENU = 2;
    private static final int FILE = 3;

    private final AppCompatActivity activity;
    private final LongSupplier generation;
    private final Result result;
    private final Map<Long, Request> pending = new HashMap<>();
    private boolean closed;

    NativeHostUi(AppCompatActivity activity, LongSupplier generation, Result result) {
        this.activity = activity;
        this.generation = generation;
        this.result = result;
    }

    private final class Request {
        final long gen;
        final long id;
        final int kind;
        Dialog dialog;
        ActivityResultLauncher<Intent> picker;

        Request(long gen, long id, int kind) {
            this.gen = gen;
            this.id = id;
            this.kind = kind;
        }

        void show(Dialog dialog) {
            this.dialog = dialog;
            dialog.setOnCancelListener(d -> cancel());
            dialog.setOnDismissListener(d -> cancel());
            dialog.show();
        }

        void cancel() {
            finish(-1, "");
        }

        void finish(int code, String text) {
            // Remove before dismissal, since dismissal and late picker results can reenter.
            if (!pending.remove(id, this)) return;
            try {
                if (picker != null) picker.unregister();
                if (dialog != null && dialog.isShowing()) dialog.dismiss();
            } catch (IllegalArgumentException detached) {
                // The window manager may already have removed the host window.
            } finally {
                if (generation.getAsLong() == gen) result.complete(gen, id, kind, code, text);
            }
        }
    }

    private void present(long gen, long id, int kind, Consumer<Request> action) {
        activity.runOnUiThread(() -> {
            if (gen == 0 || gen != generation.getAsLong() || pending.containsKey(id)) return;
            Request request = new Request(gen, id, kind);
            pending.put(id, request);
            if (closed || activity.isFinishing() || activity.isDestroyed()) {
                request.cancel();
                return;
            }
            try {
                action.accept(request);
            } catch (RuntimeException error) {
                // A missing system picker or invalid window must never strand the engine thread.
                request.cancel();
            }
        });
    }

    void hostShowInputBox(long gen, long id, String title, String prompt, String text,
                          String[] buttons) {
        present(gen, id, INPUT, request -> {
            EditText edit = KrDialogStyle.createInput(activity, text, InputType.TYPE_CLASS_TEXT);
            edit.setSelection(edit.length());
            String[] labels = {label(buttons, 0, R.string.engine_ok),
                    label(buttons, 1, R.string.engine_cancel)};
            Dialog dialog = KrDialogStyle.createDialog(activity, title, prompt, edit, labels,
                    true, false, (d, which) -> {
                        if (which == 0) request.finish(0, edit.getText().toString());
                        else request.cancel();
                    });
            KrDialogStyle.focusInput(dialog, edit);
            request.show(dialog);
        });
    }

    private String label(String[] buttons, int index, int fallback) {
        return buttons != null && index < buttons.length && buttons[index] != null
                ? buttons[index] : EngineUiText.get(activity, fallback);
    }

    void hostShowMessageBox(long gen, long id, String title, String text, String[] buttons) {
        present(gen, id, MESSAGE, request -> {
            if (buttons != null && buttons.length > 3) {
                showChoices(request, title, text, buttons, null, null);
                return;
            }
            String[] labels = buttons == null || buttons.length == 0 ? null : buttons;
            request.show(KrDialogStyle.createDialog(activity, title, text, null, labels,
                    true, false, (d, which) -> request.finish(which, "")));
        });
    }

    void hostShowMenu(long gen, long id, int x, int y, String[] captions, int[] types,
                      boolean[] checked) {
        present(gen, id, MENU, request -> showChoices(request, null, null, captions, types, checked));
    }

    private void showChoices(Request request, String title, String message, String[] captions,
                             int[] types, boolean[] checked) {
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        int color = EngineThemeColors.fromIntent(activity.getIntent()).getText();
        int rowHeight = Math.round(48 * activity.getResources().getDisplayMetrics().density);
        for (int i = 0; captions != null && i < captions.length; i++) {
            int type = types != null && i < types.length ? types[i] : 0;
            if (type == 3) continue;
            String label = captions[i] == null ? "" : captions[i];
            if (type == 1) label = (checked != null && i < checked.length && checked[i]
                    ? "☑ " : "☐ ") + label;
            if (type == 2) label += " ▸";
            final int originalIndex = i;
            TextView row = new TextView(activity);
            row.setText(label);
            row.setTextColor(color);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinHeight(rowHeight);
            row.setFocusable(true);
            row.setOnClickListener(v -> request.finish(originalIndex, ""));
            list.addView(row);
        }
        String[] cancel = {EngineUiText.get(activity, R.string.engine_cancel)};
        request.show(KrDialogStyle.createContentDialog(activity, title, message, list, cancel,
                true, true, (d, which) -> request.cancel()));
    }

    void hostShowFileDialog(long gen, long id, int mode, String title, String initial) {
        present(gen, id, FILE, request -> {
            Intent intent;
            if (mode == 2) {
                intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            } else {
                intent = new Intent(mode == 1 ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                if (mode == 1 && initial != null && !initial.isEmpty()) {
                    intent.putExtra(Intent.EXTRA_TITLE, initial);
                }
            }
            // Register only when needed. A delayed result from a dismissed picker must not
            // complete a newer request, even when the user opens another picker immediately.
            request.picker = activity.getActivityResultRegistry().register(
                    "krkr-file-" + UUID.randomUUID(),
                    new ActivityResultContracts.StartActivityForResult(), response -> {
                        Intent data = response.getData();
                        if (response.getResultCode() == Activity.RESULT_OK && data != null
                                && data.getData() != null) {
                            request.finish(0, data.getData().toString());
                        } else {
                            request.cancel();
                        }
                    });
            request.picker.launch(intent);
        });
    }

    void hostDismissRequest(long gen, long id) {
        activity.runOnUiThread(() -> {
            Request request = pending.get(id);
            if (request != null && request.gen == gen) request.cancel();
        });
    }

    void hostCancelAll(long gen) {
        activity.runOnUiThread(() -> {
            for (Request request : new ArrayList<>(pending.values())) {
                if (request.gen == gen) request.cancel();
            }
        });
    }

    void close() {
        closed = true;
        for (Request request : new ArrayList<>(pending.values())) request.cancel();
    }
}
