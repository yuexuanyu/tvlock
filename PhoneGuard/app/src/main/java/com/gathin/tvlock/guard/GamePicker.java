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
 * 「哪些应用算游戏」的选择器。
 *
 * <p>为什么不自动识别：Android 的 {@code ApplicationInfo.category} 只有被应用市场
 * 收录并打过标的 App 才是 GAME，国内游戏基本都不打（王者荣耀实测就没有）。
 * 自动识别必然漏，漏了就等于没管住，所以让家长自己勾 —— 勾一次长期有效。
 */
public final class GamePicker {

    private GamePicker() {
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

        // 按包名去重，排除自己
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

        // 按显示名排序，找起来快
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
        Set<String> chosen = GuardState.gamePkgs(act);
        for (int i = 0; i < order.size(); i++) {
            int idx = order.get(i);
            items[i] = labels.get(idx);
            pkgOf[i] = pkgs.get(idx);
            checked[i] = chosen.contains(pkgOf[i]);
        }

        new AlertDialog.Builder(act)
                .setTitle("哪些应用算「游戏」")
                .setMultiChoiceItems(items, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("保存", (d, w) -> {
                    List<String> out = new ArrayList<>();
                    for (int i = 0; i < pkgOf.length; i++) {
                        if (checked[i]) {
                            out.add(pkgOf[i]);
                        }
                    }
                    GuardState.setGamePkgs(act, out);
                    if (onDone != null) {
                        onDone.run();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }
}
