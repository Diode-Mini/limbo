/*
 * GPU driver manager.
 *
 * Mirrors the AdrenoTools driver screen used by Eden and Winlator: the
 * platform driver and Limbo's bundled Turnip build are always listed, and
 * packages imported by the user follow.  Imported packages are plain zip
 * files ("adpkg"/"wcp") with a meta.json descriptor and a shared object.
 */

package com.max2idea.android.limbo.driver;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.MaterialToolbar;
import com.limbo.emu.lib.R;

public class DriverManagerActivity extends AppCompatActivity
        implements DriverAdapter.Listener {

    private static final String DRIVER_PAGE =
            "https://github.com/K11MCH1/AdrenoToolsDrivers/releases";

    /* The platform driver only changes on a system update, so re-probing on
     * every visit would be wasted work. */
    private static final long PROBE_MAX_AGE_MS = 10 * 60 * 1000L;

    private DriverAdapter adapter;
    private RecyclerView list;
    private View emptyView;

    private final ActivityResultLauncher<Intent> importLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(),
                    result -> {
                        if (result.getResultCode() != RESULT_OK || result.getData() == null)
                            return;
                        Uri uri = result.getData().getData();
                        if (uri != null)
                            importDriver(uri);
                    });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_driver_manager);

        MaterialToolbar toolbar = findViewById(R.id.driver_toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        list = findViewById(R.id.driver_list);
        list.setLayoutManager(new LinearLayoutManager(this));
        adapter = new DriverAdapter(this, DriverStore.list(this),
                DriverStore.getSelectedId(this), this);
        list.setAdapter(adapter);

        findViewById(R.id.driver_install).setOnClickListener(v -> pickPackage());
        findViewById(R.id.driver_get).setOnClickListener(v -> openDriverPage());

        probeDrivers();
    }

    /**
     * Probes the platform driver and every imported package that has no
     * verdict yet, on a single worker thread: loading two Vulkan
     * implementations at once is asking for trouble.  Results are cached, so
     * revisiting the screen does not repeat the work.
     */
    private void probeDrivers() {
        if (!DriverProbe.available())
            return;

        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            boolean changed = false;
            boolean platformUnusable = false;

            long age = DriverStore.systemProbeAge(app);
            if (!(age > 0 && age < PROBE_MAX_AGE_MS)) {
                DriverProbe.Result result = DriverProbe.probePlatform();
                DriverStore.saveSystemProbe(app, result);
                changed = true;
                platformUnusable = result.ok && !result.usableForVmvga();
            }

            for (DriverStore.DriverInfo info : DriverStore.list(app)) {
                if (!info.isUser() || info.probed || info.library == null)
                    continue;
                DriverProbe.Result result = DriverProbe.probeDriver(
                        info.library.getAbsolutePath());
                DriverStore.saveDriverProbe(app, info, result);
                changed = true;
            }

            if (!changed)
                return;

            final boolean fallback = platformUnusable
                    && DriverStore.ID_SYSTEM.equals(
                            DriverStore.getSelectedId(app));
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed())
                    return;
                if (fallback) {
                    DriverStore.select(this, DriverStore.ID_BUILTIN);
                    Toast.makeText(this, R.string.driver_system_fallback,
                            Toast.LENGTH_LONG).show();
                }
                refresh();
            });
        }, "driver-probe").start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        adapter.reload(DriverStore.list(this));
        adapter.setSelectedId(DriverStore.getSelectedId(this));
    }

    private void pickPackage() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES,
                new String[]{"application/zip", "application/octet-stream", "*/*"});
        try {
            importLauncher.launch(intent);
        } catch (Exception e) {
            Toast.makeText(this, R.string.driver_no_file_picker, Toast.LENGTH_LONG).show();
        }
    }

    private void openDriverPage() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(DRIVER_PAGE)));
        } catch (Exception e) {
            Toast.makeText(this, R.string.driver_no_browser, Toast.LENGTH_LONG).show();
        }
    }

    private void importDriver(Uri uri) {
        Toast.makeText(this, R.string.driver_importing, Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                DriverStore.DriverInfo info = DriverStore.importPackage(this, uri);
                runOnUiThread(() -> {
                    /* Only activate a package that passed the probe; selecting
                     * an incompatible one would just black-screen the VM. */
                    if (info.usableForVmvga)
                        DriverStore.select(this, info.id);
                    refresh();
                    if (info.usableForVmvga) {
                        Toast.makeText(this,
                                getString(R.string.driver_imported, info.name),
                                Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(this,
                                getString(R.string.driver_imported_unusable,
                                        info.description),
                                Toast.LENGTH_LONG).show();
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this,
                        getString(R.string.driver_import_failed, e.getMessage()),
                        Toast.LENGTH_LONG).show());
            }
        }, "driver-import").start();
    }

    @Override
    public void onSelect(DriverStore.DriverInfo info) {
        if (!info.usableForVmvga) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.driver_unusable_title)
                    .setMessage(info.description != null
                            && !info.description.isEmpty()
                            ? info.description
                            : getString(R.string.driver_unusable_message))
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
            return;
        }
        DriverStore.select(this, info.id);
        adapter.setSelectedId(info.id);
    }

    @Override
    public void onDelete(DriverStore.DriverInfo info) {
        if (!info.removable)
            return;
        new AlertDialog.Builder(this)
                .setTitle(R.string.driver_delete)
                .setMessage(getString(R.string.driver_delete_confirm, info.name))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.driver_delete, (dialog, which) -> {
                    DriverStore.remove(this, info.id);
                    refresh();
                })
                .show();
    }
}
