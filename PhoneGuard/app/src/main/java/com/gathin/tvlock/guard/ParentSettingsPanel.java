package com.gathin.tvlock.guard;

import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/**
 * P4 真重构：家长端「学习与防沉迷 / 时段控制」大块 UI 的 facade。
 *
 * <p>原 MainActivity 的 addSettingsSection / addScheduleCard 方法体搬到这里，
 * MainActivity 保留同名 private 薄壳委托，buildUi 内调用点与门禁字面量均不动。
 * 依赖处理：{@code this} 作为 Context 改为持有的 Activity；{@code refresh()}/
 * {@code buildUi()}/{@code addWindowLimitCard()} 通过宿主 MainActivity 回调；
 * {@code dp()} 用 {@code Ui.dp(activity, ...)}；{@code P_SUB} 用 {@code KidsUi.MUTED}；
 * 内部互调的 addScheduleCard 改为本类 buildScheduleCard。
 */
final class ParentSettingsPanel {
    private final MainActivity host;
    private final MainActivity activity;

    ParentSettingsPanel(MainActivity host) {
        this.host = host;
        this.activity = host;
    }

    /** 旧 addSettingsSection 方法体，逐行迁入；只改依赖引用，不改任何字符串。 */
    void build(LinearLayout card) {

        // ── 3.9.2：赞时长模式开关 ────────────────────────
        // StudyOnTV 的核心正反馈：答对赚时间，而不是"做完题还是只有 45 分钟"。
        // 默认关（老用户行为不变），开后余额独立计算，答题时间不扣。
        {
            Switch earnSw = new Switch(activity);
            earnSw.setText("赞时长模式（答对赚时间）");
            earnSw.setTextSize(14);
            earnSw.setChecked(GuardState.earnMode(activity));
            earnSw.setOnCheckedChangeListener((b, on) -> {
                GuardState.setEarnMode(activity, on);
                if (!on) {
                    Toast.makeText(activity, "已切回固定时长模式", Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(activity, "已开启：答对题目往余额里加时间，每日上限 "
                            + GuardState.earnCapMin(activity) + " 分钟", Toast.LENGTH_LONG).show();
                }
                host.refresh();
            });
            earnSw.setPadding(0, Ui.dp(activity, 6), 0, Ui.dp(activity, 2));
            card.addView(earnSw);

            TextView earnHint = new TextView(activity);
            earnHint.setText("开启后：答题闯关不扣时间，答对按星级加时间"
                    + "（默认 1 星 1 分钟 / 2 星 3 分钟 / 3 星 5 分钟），"
                    + "余额用完才锁定。每日赚得上限可设 0 = 不限。");
            earnHint.setTextSize(12);
            earnHint.setTextColor(KidsUi.MUTED);
            earnHint.setPadding(0, 0, 0, Ui.dp(activity, 8));
            card.addView(earnHint);

            LinearLayout capRow = new LinearLayout(activity);
            capRow.setOrientation(LinearLayout.HORIZONTAL);
            capRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
            TextView capLabel = new TextView(activity);
            capLabel.setText("每日赚得上限（分钟，0=不限）");
            capLabel.setTextSize(13);
            capLabel.setTextColor(Ui.INK);
            capLabel.setPadding(0, Ui.dp(activity, 4), Ui.dp(activity, 10), Ui.dp(activity, 4));
            capRow.addView(capLabel);
            EditText capEdit = new EditText(activity);
            capEdit.setText(String.valueOf(GuardState.earnCapMin(activity)));
            capEdit.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
            capEdit.setTextSize(13);
            capEdit.setSingleLine(true);
            capEdit.setPadding(Ui.dp(activity, 8), Ui.dp(activity, 4), Ui.dp(activity, 8), Ui.dp(activity, 4));
            capRow.addView(capEdit);
            capRow.addView(smallBtn("保存上限", () -> {
                int v = 0;
                try {
                    v = Integer.parseInt(capEdit.getText().toString().trim());
                } catch (Exception e) {
                    v = 0;
                }
                GuardState.setEarnCapMin(activity, v);
                Toast.makeText(activity, "上限已设为 " + (v <= 0 ? "不限" : v + " 分钟"),
                        Toast.LENGTH_SHORT).show();
            }));
            card.addView(capRow);

            // 3.9.3：星级差异化奖励 —— 1/2/3 星各值多少分钟（支持一位小数）
            TextView starHint = new TextView(activity);
            starHint.setText("答得越准给得越多：3 星那局又快又准，1 星是磕磕绊绊蒙对的。");
            starHint.setTextSize(12);
            starHint.setTextColor(Ui.INK);
            starHint.setPadding(0, Ui.dp(activity, 6), 0, Ui.dp(activity, 2));
            card.addView(starHint);

            EditText[] starEdits = new EditText[3];
            String[] starNames = {"1 星", "2 星", "3 星"};
            for (int si = 1; si <= 3; si++) {
                LinearLayout starRow = new LinearLayout(activity);
                starRow.setOrientation(LinearLayout.HORIZONTAL);
                starRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
                TextView starLabel = new TextView(activity);
                starLabel.setText(starNames[si - 1] + " 值多少分钟");
                starLabel.setTextSize(13);
                starLabel.setTextColor(Ui.INK);
                starLabel.setPadding(0, Ui.dp(activity, 4), Ui.dp(activity, 10), Ui.dp(activity, 4));
                starRow.addView(starLabel);
                EditText starEdit = new EditText(activity);
                int tenths = GuardState.earnStarTenths(activity, si);
                starEdit.setText(String.format(java.util.Locale.US, "%.1f", tenths / 10.0));
                starEdit.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                        | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
                starEdit.setTextSize(13);
                starEdit.setSingleLine(true);
                starEdit.setPadding(Ui.dp(activity, 8), Ui.dp(activity, 4), Ui.dp(activity, 8), Ui.dp(activity, 4));
                starRow.addView(starEdit);
                starEdits[si - 1] = starEdit;
                card.addView(starRow);
            }
            card.addView(smallBtn("保存星级奖励", () -> {
                for (int si = 1; si <= 3; si++) {
                    double v = 0;
                    try {
                        v = Double.parseDouble(
                                starEdits[si - 1].getText().toString().trim());
                    } catch (Exception e) {
                        continue;
                    }
                    int tenths = (int) Math.round(Math.max(0, v) * 10);
                    GuardState.setEarnStarTenths(activity, si, tenths);
                }
                Toast.makeText(activity,
                        "已保存：" + fmtStarRewardText(activity), Toast.LENGTH_SHORT).show();
            }));

            // 3.9.6：答错立即重练（StudyOnTV 借鉴项）——答错不直接翻页，
            // 换个选项顺序把同一题再问一遍，直到答对（最多 3 次）。
            {
                Switch retrySw = new Switch(activity);
                retrySw.setText("答错立即重练（同题换个顺序再做）");
                retrySw.setTextSize(14);
                retrySw.setChecked(GuardState.retryOnWrong(activity));
                retrySw.setOnCheckedChangeListener((b, on) -> {
                    GuardState.setRetryOnWrong(activity, on);
                    Toast.makeText(activity, on ? "已开启：答错会换个选项顺序重来，直到答对"
                            : "已关闭：答错按原节奏直接进入下一题", Toast.LENGTH_SHORT).show();
                });
                retrySw.setPadding(0, Ui.dp(activity, 6), 0, Ui.dp(activity, 8));
                card.addView(retrySw);
            }

            // Phase3：答错自动跳过（与 retryOnWrong 独立，默认开）
            {
                Switch autoSw = new Switch(activity);
                autoSw.setText("答错自动跳过，换一题继续（不卡同题）");
                autoSw.setTextSize(14);
                autoSw.setChecked(GuardState.autoSkipWrong(activity));
                autoSw.setOnCheckedChangeListener((b, on) -> {
                    GuardState.setAutoSkipWrong(activity, on);
                    Toast.makeText(activity, on ? "已开启：答错直接下一题，不卡"
                            : "已关闭：答错会留在当前题，直到答对或超时", Toast.LENGTH_SHORT).show();
                });
                autoSw.setPadding(0, Ui.dp(activity, 6), 0, Ui.dp(activity, 8));
                card.addView(autoSw);
            }

            // 3.9.7：锁定时禁止改系统设置（StudyOnTV 借鉴项）——
            // 锁定态下孩子溜进设置关权限/卸载时，无障碍服务自动踢回桌面。
            {
                Switch blockSw = new Switch(activity);
                blockSw.setText("锁定时禁止改系统设置（防关权限/卸载）");
                blockSw.setTextSize(14);
                blockSw.setChecked(GuardState.blockSettingsWhenLocked(activity));
                blockSw.setOnCheckedChangeListener((b, on) -> {
                    GuardState.setBlockSettingsWhenLocked(activity, on);
                    Toast.makeText(activity, on ? "已开启：锁定时间进设置会自动退出"
                                    : "已关闭：锁定时间也能进系统设置",
                            Toast.LENGTH_SHORT).show();
                });
                blockSw.setPadding(0, Ui.dp(activity, 6), 0, Ui.dp(activity, 8));
                card.addView(blockSw);
            }

            // 3.9.18：闯关背景音乐 + 答对/答错音效（孩子提议，像消消乐）。
            // 默认开，尊重系统静音，家长可一键关。
            {
                Switch musicSw = new Switch(activity);
                musicSw.setText("闯关音乐（背景音乐+答对答错音效）");
                musicSw.setTextSize(14);
                musicSw.setChecked(GuardState.challengeMusic(activity));
                musicSw.setOnCheckedChangeListener((b, on) -> {
                    GuardState.setChallengeMusic(activity, on);
                    Toast.makeText(activity, on ? "已开启：闯关时有背景音乐和答对/答错音效"
                                    : "已关闭：闯关静音，只保留震动与文字反馈",
                            Toast.LENGTH_SHORT).show();
                });
                musicSw.setPadding(0, Ui.dp(activity, 6), 0, Ui.dp(activity, 8));
                card.addView(musicSw);
            }

            // 6篇文章借鉴A：分步讲解朗读（给识字少的孩子念讲解，系统TTS+降级）
            {
                Switch ttsSw = new Switch(activity);
                ttsSw.setText("讲解朗读（念出错题的分步讲解）");
                ttsSw.setTextSize(14);
                ttsSw.setChecked(GuardState.explainTts(activity));
                ttsSw.setOnCheckedChangeListener((b, on) -> {
                    GuardState.setExplainTts(activity, on);
                    Toast.makeText(activity, on ? "已开启：答错后讲解可点🔊朗读"
                                    : "已关闭：讲解只显示文字",
                            Toast.LENGTH_SHORT).show();
                });
                ttsSw.setPadding(0, Ui.dp(activity, 6), 0, Ui.dp(activity, 8));
                card.addView(ttsSw);
            }

            // 界面主题：白色弹窗夜里太晃眼，允许按时间/系统自动切换或用家长指定
            {
                TextView themeTitle = Ui.title(activity, "界面主题（弹窗不会白得晃眼）");
                themeTitle.setPadding(0, Ui.dp(activity, 10), 0, Ui.dp(activity, 4));
                card.addView(themeTitle);

                final int curMode = ThemeKit.mode(activity);
                final String[] names = {"自动（白天浅色、夜间深色）", "始终浅色（白天）", "始终深色（夜间）"};
                final RadioGroup tg = new RadioGroup(activity);
                tg.setOrientation(RadioGroup.VERTICAL);
                for (int k = 0; k < names.length; k++) {
                    RadioButton rb = new RadioButton(activity);
                    rb.setId(100 + k);
                    rb.setText(names[k]);
                    rb.setTextSize(14);
                    rb.setChecked(k == curMode);
                    final int m = k;
                    rb.setOnClickListener(v -> {
                        ThemeKit.setMode(activity, m);
                        Toast.makeText(activity, "已切换：" + names[m] + "，重开应用后完全生效",
                                Toast.LENGTH_SHORT).show();
                        host.rebuildUiFromPanel();
                    });
                    tg.addView(rb);
                }
                card.addView(tg);

                TextView themeNote = Ui.note(activity,
                        "当前：" + (ThemeKit.isNight(activity) ? "夜间深色" : "白天浅色")
                                + "（19:30–06:30 自动视为夜间）");
                themeNote.setPadding(0, Ui.dp(activity, 2), 0, Ui.dp(activity, 8));
                card.addView(themeNote);
            }

            host.addWindowLimitCard(card);
            buildScheduleCard(card);
        }
    }

    /** 旧 addScheduleCard 方法体，逐行迁入；保持 7×48 网格逻辑不变。 */
    void buildScheduleCard(LinearLayout card) {

        card.addView(Ui.title(activity, "时段控制"));
        TextView hint = new TextView(activity);
        hint.setText("画出「可以用手机」的时间。灰格 = 不许用，点了就锁屏提醒休息。"
                + "不做任何设置 = 全天可用。");
        hint.setTextSize(12);
        hint.setTextColor(KidsUi.MUTED);
        hint.setPadding(0, 0, 0, Ui.dp(activity, 8));
        card.addView(hint);

        Switch sw = new Switch(activity);
        sw.setText("启用时段控制");
        sw.setTextSize(14);
        sw.setChecked(GuardState.scheduleOn(activity));
        card.addView(sw);

        // 模式选择（三档语义，Phase2 新增 MODE_LOCK_IN）
        android.widget.RadioGroup rg = new android.widget.RadioGroup(activity);
        rg.setOrientation(android.widget.RadioGroup.VERTICAL);
        android.widget.RadioButton rbLock = new android.widget.RadioButton(activity);
        rbLock.setText("允许时段外：锁定，不许用（睡觉/上课时间用这个）");
        rbLock.setTextSize(13);
        rbLock.setId(1001);
        android.widget.RadioButton rbFree = new android.widget.RadioButton(activity);
        rbFree.setText("允许时段外：自由看，不锁");
        rbFree.setTextSize(13);
        rbFree.setId(1002);
        android.widget.RadioButton rbLockIn = new android.widget.RadioButton(activity);
        rbLockIn.setText("仅时段内需答题锁（推荐）——时段外完全不锁");
        rbLockIn.setTextSize(13);
        rbLockIn.setId(1003);
        rg.addView(rbLock);
        rg.addView(rbFree);
        rg.addView(rbLockIn);
        int sm = GuardState.scheduleMode(activity);
        rg.check(sm == GuardState.MODE_FREE_OUT ? 1002
                : sm == GuardState.MODE_LOCK_IN ? 1003 : 1001);
        card.addView(rg);

        // 网格
        final int cellW = Ui.dp(activity, 12);
        final int cellH = Ui.dp(activity, 16);
        LinearLayout grid = new LinearLayout(activity);
        grid.setOrientation(LinearLayout.HORIZONTAL);
        grid.setPadding(0, Ui.dp(activity, 10), 0, Ui.dp(activity, 6));

        // 左侧行标签
        LinearLayout labels = new LinearLayout(activity);
        labels.setOrientation(LinearLayout.VERTICAL);
        String[] dayNames = {"日", "一", "二", "三", "四", "五", "六"};
        for (int d = 0; d < 7; d++) {
            TextView t = new TextView(activity);
            t.setText(dayNames[d]);
            t.setTextSize(11);
            t.setTextColor(Ui.INK);
            t.setHeight(cellH);
            t.setGravity(android.view.Gravity.CENTER_VERTICAL);
            labels.addView(t);
        }
        grid.addView(labels);

        final View[][] cells = new View[7][48];
        for (int d = 0; d < 7; d++) {
            LinearLayout col = new LinearLayout(activity);
            col.setOrientation(LinearLayout.VERTICAL);
            for (int sl = 0; sl < 48; sl++) {
                View v = new View(activity);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cellW, cellH);
                lp.setMargins(1, 1, 1, 1);
                v.setLayoutParams(lp);
                v.setBackgroundColor(GuardState.slotAllowed(activity, d, sl)
                        ? Ui.SOFT : Ui.SOFT_LINE);
                final int fd = d;
                final int fs = sl;
                v.setOnClickListener(x -> {
                    boolean nowOn = GuardState.slotAllowed(activity, fd, fs);
                    GuardState.setSlot(activity, fd, fs, !nowOn);
                    v.setBackgroundColor(!nowOn ? Ui.SOFT : Ui.SOFT_LINE);
                });
                cells[d][sl] = v;
                col.addView(v);
            }
            grid.addView(col);
        }
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(activity);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(grid);
        card.addView(hs);

        // 模板 + 整行开关
        final Runnable refreshGrid = () -> {
            for (int d = 0; d < 7; d++) {
                for (int sl = 0; sl < 48; sl++) {
                    cells[d][sl].setBackgroundColor(GuardState.slotAllowed(activity, d, sl)
                            ? Ui.SOFT : Ui.SOFT_LINE);
                }
            }
        };
        LinearLayout tplRow = new LinearLayout(activity);
        tplRow.setOrientation(LinearLayout.HORIZONTAL);
        tplRow.setPadding(0, Ui.dp(activity, 8), 0, Ui.dp(activity, 4));
        tplRow.addView(smallBtn("睡觉时间 22-6:30", () -> {
            GuardState.applySleepTemplate(activity);
            refreshGrid.run();
            Toast.makeText(activity, "已设为 22:00–06:30 不可用", Toast.LENGTH_SHORT).show();
        }));
        tplRow.addView(smallBtn("上学日 7-21:30", () -> {
            GuardState.applySchoolTemplate(activity);
            refreshGrid.run();
            Toast.makeText(activity, "上学日 07:00–21:30 可用，周末放开", Toast.LENGTH_SHORT).show();
        }));
        card.addView(tplRow);

        LinearLayout dayRow = new LinearLayout(activity);
        dayRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int d = 0; d < 7; d++) {
            final int fd = d;
            Button b = Ui.chip(activity, dayNames[d], false, null);
            b.setTextSize(12);
            b.setOnClickListener(x -> {
                // 整列切换：当前列哪怕有一格允许就全禁，全禁则全放开
                boolean anyOn = false;
                for (int sl = 0; sl < 48; sl++) {
                    if (GuardState.slotAllowed(activity, fd, sl)) {
                        anyOn = true;
                        break;
                    }
                }
                GuardState.setDaySlots(activity, fd, !anyOn);
                refreshGrid.run();
                Toast.makeText(activity, "周" + dayNames[fd] + (anyOn ? " 整天禁用" : " 全天放开"),
                        Toast.LENGTH_SHORT).show();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(activity, 34), 1f);
            lp.setMargins(1, 0, 1, 0);
            b.setLayoutParams(lp);
            dayRow.addView(b);
        }
        card.addView(dayRow);

        // ---------- 节假日 ----------
        LinearLayout holiBox = new LinearLayout(activity);
        holiBox.setOrientation(LinearLayout.VERTICAL);
        holiBox.setPadding(0, Ui.dp(activity, 10), 0, 0);

        TextView holiTitle = new TextView(activity);
        holiTitle.setText("节假日与调休");
        holiTitle.setTextSize(15);
        holiTitle.setTextColor(Ui.INK);
        holiBox.addView(holiTitle);

        TextView holiHint = new TextView(activity);
        holiHint.setText("放假的日子按周末规则走，调休上班的周六按上学日走。"
                + "不用联网，下面是本地表，可以自己加（寒暑假记得填上）。");
        holiHint.setTextSize(12);
        holiHint.setTextColor(KidsUi.MUTED);
        holiHint.setPadding(0, Ui.dp(activity, 2), 0, Ui.dp(activity, 6));
        holiBox.addView(holiHint);

        Switch swHoliday = new Switch(activity);
        swHoliday.setText("节假日按周末规则");
        swHoliday.setTextSize(14);
        swHoliday.setChecked(GuardState.holidayAsWeekend(activity));
        holiBox.addView(swHoliday);

        EditText holiEdit = new EditText(activity);
        holiEdit.setTextSize(12);
        holiEdit.setHint("放假日期，如 2026-10-01,2026-10-02");
        holiEdit.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        holiEdit.setMinLines(2);
        holiEdit.setMaxLines(4);
        holiEdit.setText(GuardState.holidayDaysRaw(activity));
        holiBox.addView(holiEdit);

        EditText workEdit = new EditText(activity);
        workEdit.setTextSize(12);
        workEdit.setHint("调休上班日，如 2026-10-10");
        workEdit.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        workEdit.setText(GuardState.workdaysRaw(activity));
        holiBox.addView(workEdit);

        TextView holiStatus = new TextView(activity);
        holiStatus.setTextSize(12);
        holiStatus.setTextColor(Ui.GOOD_TXT);
        holiStatus.setPadding(0, Ui.dp(activity, 4), 0, Ui.dp(activity, 2));
        holiStatus.setText("今天：" + (GuardState.isMakeupWorkday(activity) ? "调休上班日（按上学日）"
                : GuardState.isHolidayToday(activity) ? "节假日（按周末）" : "普通日子"));
        holiBox.addView(holiStatus);

        LinearLayout holiRow = new LinearLayout(activity);
        holiRow.setOrientation(LinearLayout.HORIZONTAL);
        int thisYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR);
        holiRow.addView(smallBtn("按 " + thisYear + " 年填好", () -> {
            GuardState.fillHolidayTable(activity, thisYear);
            holiEdit.setText(GuardState.holidayDaysRaw(activity));
            workEdit.setText(GuardState.workdaysRaw(activity));
            Toast.makeText(activity, "已填入 " + thisYear + " 年节假日（" 
                    + GuardState.holidayDaysRaw(activity).split(",").length + " 天）",
                    Toast.LENGTH_SHORT).show();
        }));
        holiRow.addView(smallBtn("保存节假日", () -> {
            GuardState.setHolidayAsWeekend(activity, swHoliday.isChecked());
            GuardState.setHolidayDaysRaw(activity, holiEdit.getText().toString());
            GuardState.setWorkdaysRaw(activity, workEdit.getText().toString());
            holiEdit.setText(GuardState.holidayDaysRaw(activity));
            workEdit.setText(GuardState.workdaysRaw(activity));
            holiStatus.setText("今天：" + (GuardState.isMakeupWorkday(activity) ? "调休上班日（按上学日）"
                    : GuardState.isHolidayToday(activity) ? "节假日（按周末）" : "普通日子"));
            Toast.makeText(activity, "节假日表已保存", Toast.LENGTH_SHORT).show();
        }));
        holiBox.addView(holiRow);
        card.addView(holiBox);

        card.addView(smallBtn("保存时段设置", () -> {
            GuardState.setScheduleOn(activity, sw.isChecked());
            int checkedId = rg.getCheckedRadioButtonId();
            int mode = checkedId == 1002 ? GuardState.MODE_FREE_OUT
                    : checkedId == 1003 ? GuardState.MODE_LOCK_IN
                    : GuardState.MODE_LOCK_OUT;
            GuardState.setScheduleMode(activity, mode);
            String modeName = mode == GuardState.MODE_FREE_OUT ? "时段外自由看"
                    : mode == GuardState.MODE_LOCK_IN ? "仅时段内需答题"
                    : "时段外锁定";
            String msg = sw.isChecked()
                    ? "时段控制已开启（" + modeName + "）"
                    : "时段控制已关闭，全天可用";
            Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show();
        }));
    }

    private Button smallBtn(String text, Runnable onClick) {
        Button b = Ui.chip(activity, text, false, null);
        b.setOnClickListener(v -> onClick.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(activity, 40), 1f);
        lp.rightMargin = Ui.dp(activity, 6);
        b.setLayoutParams(lp);
        return b;
    }

    /** 3.9.3：把三档星级单价说成一句人话，保存后给家长确认。 */
    private static String fmtStarRewardText(android.content.Context ctx) {
        StringBuilder sb = new StringBuilder();
        for (int si = 1; si <= 3; si++) {
            int tenths = com.gathin.tvlock.guard.GuardState.earnStarTenths(ctx, si);
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append(si).append("星 ").append(fmtTenths(tenths)).append("分钟");
        }
        return sb.toString();
    }

    private static String fmtTenths(int tenths) {
        if (tenths % 10 == 0) {
            return String.valueOf(tenths / 10);
        }
        return String.format(java.util.Locale.US, "%.1f", tenths / 10.0);
    }
}
