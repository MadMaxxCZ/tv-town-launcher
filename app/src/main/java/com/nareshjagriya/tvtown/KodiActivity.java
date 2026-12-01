package com.nareshjagriya.tvtown;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.InputType;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A plain list of the viewer's own films in Kodi's library; choosing one plays it in Kodi. */
public class KodiActivity extends Activity {

    private final ExecutorService net = Executors.newSingleThreadExecutor();
    private final List<KodiLibrary.Movie> films = new ArrayList<>();
    private ArrayAdapter<String> adapter;
    private TextView status;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        int pad = Math.round(32 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        status = new TextView(this);
        status.setTextSize(18);
        root.addView(status);

        LinearLayout buttons = new LinearLayout(this);
        button(buttons, "Reload", this::load);
        button(buttons, "Connection", this::settings);
        button(buttons, "Open Kodi", this::openKodi);
        root.addView(buttons);

        adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<>());
        ListView list = new ListView(this);
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, position, id) -> play(films.get(position)));
        root.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(root);
        load();
    }

    @Override
    protected void onDestroy() {
        net.shutdownNow();
        super.onDestroy();
    }

    private void button(LinearLayout row, String text, Runnable action) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(v -> action.run());
        row.addView(b);
    }

    private SharedPreferences prefs() {
        return getSharedPreferences("kodi", MODE_PRIVATE);
    }

    private int port() {
        return prefs().getInt("port", 8080);
    }

    private String user() {
        return prefs().getString("user", "kodi");
    }

    private String password() {
        return prefs().getString("password", "");
    }

    private void load() {
        status.setText("Loading the Kodi library…");
        final int port = port();
        final String user = user(), password = password();
        net.execute(() -> {
            try {
                List<KodiLibrary.Movie> got = KodiLibrary.movies(port, user, password);
                runOnUiThread(() -> show(got, got.isEmpty()
                        ? "No films from a drive, SMB or NFS in the Kodi library."
                        : "My films in Kodi: " + got.size()));
            } catch (KodiLibrary.Denied e) {
                runOnUiThread(() -> show(new ArrayList<>(), "Kodi refused the name or password. Choose Connection."));
            } catch (Exception e) {
                runOnUiThread(() -> show(new ArrayList<>(), "Kodi is not answering. Open Kodi, switch on Settings → "
                        + "Services → Control → Allow remote control via HTTP, then choose Reload."));
            }
        });
    }

    private void show(List<KodiLibrary.Movie> got, String text) {
        status.setText(text);
        films.clear();
        films.addAll(got);
        adapter.clear();
        for (KodiLibrary.Movie m : got) adapter.add(m.year > 0 ? m.title + " (" + m.year + ")" : m.title);
    }

    private void play(KodiLibrary.Movie film) {
        final int port = port();
        final String user = user(), password = password();
        net.execute(() -> {
            try {
                KodiLibrary.play(port, user, password, film.id);
                runOnUiThread(this::openKodi);
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this, "Kodi could not play the film.", Toast.LENGTH_LONG).show());
            }
        });
    }

    private void openKodi() {
        Intent i = getPackageManager().getLeanbackLaunchIntentForPackage(KodiLibrary.PKG);
        if (i == null) i = getPackageManager().getLaunchIntentForPackage(KodiLibrary.PKG);
        if (i != null) startActivity(i);
        else Toast.makeText(this, "Kodi is not installed.", Toast.LENGTH_LONG).show();
    }

    private void settings() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        EditText port = field(form, "Port", String.valueOf(port()), InputType.TYPE_CLASS_NUMBER);
        EditText user = field(form, "User name", user(), InputType.TYPE_CLASS_TEXT);
        EditText password = field(form, "Password", password(),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        new AlertDialog.Builder(this).setTitle("Connect to Kodi").setView(form)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, w) -> {
                    int p = 8080;
                    try {
                        p = Integer.parseInt(port.getText().toString().trim());
                    } catch (NumberFormatException ignored) {
                    }
                    if (p < 1 || p > 65535) p = 8080;
                    prefs().edit().putInt("port", p).putString("user", user.getText().toString().trim())
                            .putString("password", password.getText().toString()).apply();
                    load();
                }).show();
    }

    private EditText field(LinearLayout form, String hint, String value, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(type);
        e.setText(value);
        form.addView(e);
        return e;
    }
}
