package com.gathin.tvlock.guard;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 「哪些应用不管控（豁免）」的选择器，与 {@link GamePicker} 同一套交互。
 *
 * <p>豁免应用：家长勾选后，该 App 在前台时锁不计时、不弹题、不弹休息
 * （例如网课、学习类 App）。走 {@code exempt_raw} 存储，{@link GuardState#isExempt} 判定。
 */
public final class ExemptPicker {

    private ExemptPicker() {
    }

    public static void show(final Activity act, final Runnable onDone) {
        final PackageManager pm = act.getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN);
        launcher.addCategory(Intent.CATEGORY_LAUNCHER);

        List<ResolveInfo> ris;
        try {
            ris = pm.queryIntentActivities(launcher, 0);
        } catch (Throwable t) {
            return;
        }

        final List<String> pkgs = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ResolveInfo ri : ris) {
            if (ri.activityInfo == null) {
                continue;
            }
            String p = ri.activityInfo.packageName;
            if (p == null || p.equals(act.getPackageName()) || !seen.add(p)) {
                continue;
            }
            CharSequence cs = ri.loadLabel(pm);
            pkgs.add(p);
            labels.add((cs == null ? p : cs.toString()) + "\n" + p);
        }

        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < labels.size(); i++) {
            order.add(i);
        }
        Collections.sort(order, new Comparator<Integer>() {
            @Override
            public int compare(Integer a, Integer b) {
                return labels.get(a).compareToIgnoreCase(labels.get(b));
            }
        });

        final String[] items = new String[order.size()];
        final String[] pkgOf = new String[order.size()];
        final boolean[] checked = new boolean[order.size()];
        Set<String> chosen = GuardState.exemptPkgs(act);
        for (int i = 0; i < order.size(); i++) {
            int idx = order.get(i);
            items[i] = labels.get(idx);
            pkgOf[i] = pkgs.get(idx);
            checked[i] = chosen.contains(pkgOf[i]);
        }

        new AlertDialog.Builder(act)
                .setTitle("哪些应用不管控（豁免）")
                .setMultiChoiceItems(items, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("保存", (d, w) -> {
                    List<String> out = new ArrayList<>();
                    for (int i = 0; i < pkgOf.length; i++) {
                        if (checked[i]) {
                            out.add(pkgOf[i]);
                        }
                    }
                    GuardState.setExemptPkgs(act, out);
                    if (onDone != null) {
                        onDone.run();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }
}
