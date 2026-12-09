package com.gathin.tvlock.guard;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Locale;

import org.json.JSONObject;

/**
 * 宠物陪伴主页（docs/76 P1）。
 *
 * <p>孩子在这里看自己的宠物、摸摸它、陪它聊两句、做完护眼休息打卡。
 * 数据全部走服务端权威接口（/api/v1/pet/*），客户端只渲染、不记账：
 * 5 维属性、进化形态、每日上限都由服务端算好返回，客户端不伪造。
 *
 * <p>和 {@link KidsRankActivity} 同一套边界：网络在子线程、回包 runOnUiThread、
 * loadSeq 丢弃过期回调；看宠物也算学习场景，ChallengeGate.onEnter 不被知守打断。
 */
public class PetActivity extends Activity {

    private static final String[] ATTR_LABELS = {"📚 学识", "💛 亲密", "👁 守护", "⚡ 活力", "🛡 勇气"};
    private static final String[] ATTR_KEYS = {"learn", "bond", "eye", "energy", "brave"};
    private static final String[] FORM_NAMES = {"蛋宝宝", "小奶兽", "小狐狸", "守护神兽"};

    private LinearLayout root;
    private TextView nameView;
    private TextView levelView;
    private TextView phraseView;
    private TextView attrView;
    private TextView limitView;
    private PetView petView;
    private int childId;
    private int loadSeq = 0;
    /** 当前形态，点宠物弹跳动画用。 */
    private int form = 1;
    /** 宠物回应播报（复用讲解 TTS，尊重家长开关与静音）。 */
    private ExplainTts petTts;
    /** 🎤 说话请求码。 */
    private static final int REQ_VOICE = 3001;

    @Override
    protected void onResume() {
        super.onResume();
        ChallengeGate.onEnter();
        loadState();
    }

    @Override
    protected void onPause() {
        ChallengeGate.onExit();
        if (petTts != null) {
            petTts.stop();
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (petTts != null) {
            petTts.release();
            petTts = null;
        }
        super.onDestroy();
    }

    /** 🎤 说话 → 系统语音识别 → 识别结果回填输入框并自动发送。 */
    private void startVoiceInput() {
        // Android 6+ 危险权限：录音需运行时申请。系统 RecognizerIntent 也可能自己申请，
        // 但我们提前申请可以让没有 RECORD_AUDIO 授权时明确提示，而不是识别页一闪而过。
        if (android.os.Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, REQ_VOICE);
            return;
        }
        launchRecognizer();
    }

    private void launchRecognizer() {
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.CHINESE.getLanguage());
        intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "和宠物说句话吧～");
        try {
            startActivityForResult(intent, REQ_VOICE);
        } catch (Exception e) {
            Toast.makeText(this, "这台设备没有语音输入，请用文字输入", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_VOICE) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                launchRecognizer();
            } else {
                Toast.makeText(this, "需要允许录音才能说话哦～", Toast.LENGTH_SHORT).show();
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_VOICE || resultCode != RESULT_OK || data == null) {
            return;
        }
        ArrayList<String> results = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if (results == null || results.isEmpty()) {
            Toast.makeText(this, "没听清，再说一次吧～", Toast.LENGTH_SHORT).show();
            return;
        }
        String spoken = results.get(0).trim();
        if (spoken.isEmpty()) {
            return;
        }
        // 把识别结果当作一次「陪它聊聊」发给服务端（话术仍是本地库，不接 AI）。
        JSONObject body = new JSONObject();
        try {
            body.put("child_id", childId);
            body.put("text", spoken);
        } catch (Exception ignored) {
        }
        postPet("/api/v1/pet/talk", body.toString(), null);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            if (getResources().getBoolean(R.bool.allow_landscape)) {
                setRequestedOrientation(android.content.pm.ActivityInfo
                        .SCREEN_ORIENTATION_UNSPECIFIED);
            }
        } catch (Throwable ignored) {
        }
        setTitle("我的宠物");
        childId = getSharedPreferences("guard", MODE_PRIVATE).getInt("kid_child_id", 0);
        petTts = new ExplainTts(this);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(KidsUi.PAGE);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 18);
        root.setPadding(pad, pad, pad, pad);
        sv.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(KidsUi.isWide(this) ? KidsUi.adaptiveFrame(this, sv) : sv);

        TextView title = new TextView(this);
        title.setText("🐾 我的宠物");
        title.setTextSize(24);
        title.setTextColor(KidsUi.INK);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView tip = new TextView(this);
        tip.setText("学习、闯关、护眼休息都会让它长大～");
        tip.setTextSize(14);
        tip.setTextColor(KidsUi.MUTED);
        tip.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 12));
        root.addView(tip);

        // 手绘宠物（呼吸/眨眼/点一下弹跳）
        petView = new PetView(this);
        petView.setForm(form);
        petView.setOnPetClickListener(() -> postPet("/api/v1/pet/interact", childJson(), "摸摸成功 💛"));
        LinearLayout.LayoutParams pvp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 240));
        pvp.topMargin = Ui.dp(this, 4);
        root.addView(petView, pvp);

        nameView = label("", 22, KidsUi.INK, true, 10);
        levelView = label("", 16, KidsUi.MUTED, false, 2);
        phraseView = label("正在认识你…", 17, KidsUi.CANDY_BLUE, false, 8);
        attrView = label("", 15, KidsUi.INK, false, 12);
        limitView = label("", 13, KidsUi.MUTED, false, 6);
        root.addView(nameView);
        root.addView(levelView);
        root.addView(phraseView);
        root.addView(attrView);
        root.addView(limitView);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        actions.setPadding(0, Ui.dp(this, 14), 0, 0);

        // 陪聊：一行输入 + 发送
        EditText input = new EditText(this);
        input.setHint("和它说句话吧…");
        input.setTextColor(KidsUi.INK);
        input.setHintTextColor(KidsUi.MUTED);
        input.setBackground(Ui.round(KidsUi.PANEL_BG, 0, this));
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 10));
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        inputLp.topMargin = Ui.dp(this, 10);
        actions.addView(input, inputLp);

        Button talk = KidsUi.softPill(this, "💬 陪它聊聊", 48, v -> {
            String text = input.getText().toString().trim();
            if (text.isEmpty()) {
                Toast.makeText(this, "先写一句话吧～", Toast.LENGTH_SHORT).show();
                return;
            }
            JSONObject body = new JSONObject();
            try {
                body.put("child_id", childId);
                body.put("text", text);
            } catch (Exception ignored) {
            }
            postPet("/api/v1/pet/talk", body.toString(), null);
            input.setText("");
        });
        actions.addView(talk, pillMargin());

        Button voice = KidsUi.softPill(this, "🎤 和它说话（语音）", 48, v -> startVoiceInput());
        actions.addView(voice, pillMargin());

        Button rest = KidsUi.softPill(this, "🌤 护眼休息打卡 +守护值", 48,
                v -> postPet("/api/v1/pet/rest", childJson(), "休息完成，眼睛很棒 🌤"));
        actions.addView(rest, pillMargin());

        Button refresh = KidsUi.softPill(this, "🔄 刷新状态", 46, v -> loadState());
        actions.addView(refresh, pillMargin());
        root.addView(actions);
    }

    /** 宠物回应播报：剥掉引号后用 ExplainTts 念出来；不可用时静默降级。 */
    private void speakReply(String phrase) {
        if (petTts == null) {
            return;
        }
        String spoken = phrase.replace("“", "").replace("”", "").trim();
        petTts.speak(spoken);
    }

    private String childJson() {
        JSONObject body = new JSONObject();
        try {
            body.put("child_id", childId);
        } catch (Exception ignored) {
        }
        return body.toString();
    }

    private TextView label(String text, int size, int color, boolean bold, int topMarginDp) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) {
            t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        }
        t.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, topMarginDp);
        t.setLayoutParams(lp);
        return t;
    }

    private LinearLayout.LayoutParams pillMargin() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, 10);
        return lp;
    }

    /** GET /api/v1/pet/state — 渲染宠物状态。 */
    private void loadState() {
        final int seq = ++loadSeq;
        if (childId <= 0) {
            phraseView.setText("请先让家长在「家长模式」登录并建档");
            return;
        }
        new Thread(() -> {
            try {
                String resp = ConfigSync.challengeGet(this,
                        "/api/v1/pet/state?child_id=" + childId);
                JSONObject o = new JSONObject(resp);
                JSONObject pet = o.optJSONObject("pet");
                if (pet == null) {
                    throw new IllegalStateException("回包缺少 pet");
                }
                final String name = pet.optString("name", "小伙伴");
                final int level = pet.optInt("level", 1);
                final int exp = pet.optInt("exp", 0);
                final int evolved = pet.optInt("evolved", 1);
                final String phrase = pet.optString("phrase", "");
                JSONObject attrs = pet.optJSONObject("attrs");
                final int[] vals = new int[ATTR_KEYS.length];
                if (attrs != null) {
                    for (int i = 0; i < ATTR_KEYS.length; i++) {
                        vals[i] = attrs.optInt(ATTR_KEYS[i], 0);
                    }
                }
                final int talkToday = pet.optInt("talk_today", 0);
                final int talkLimit = pet.optInt("talk_limit", 30);
                final int restToday = pet.optInt("rest_today", 0);
                final int restLimit = pet.optInt("rest_limit", 8);
                runOnUiThread(() -> {
                    if (seq != loadSeq) {
                        return;
                    }
                    form = evolved;
                    petView.setForm(evolved);
                    nameView.setText(name + " · " + (evolved >= 1 && evolved <= 4
                            ? FORM_NAMES[evolved - 1] : "伙伴"));
                    levelView.setText("Lv." + level + " · 经验 " + exp
                            + " · 下一级还需 " + (20 - exp % 20));
                    phraseView.setText("“" + phrase + "”");
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < ATTR_LABELS.length; i++) {
                        if (i > 0) {
                            sb.append("   ");
                        }
                        sb.append(ATTR_LABELS[i]).append(" ").append(vals[i]);
                    }
                    attrView.setText(sb.toString());
                    limitView.setText("今天陪聊 " + talkToday + "/" + talkLimit
                            + "  ·  护眼休息 " + restToday + "/" + restLimit);
                });
            } catch (Exception e) {
                final String msg = e.getMessage() == null ? "网络错误" : e.getMessage();
                runOnUiThread(() -> {
                    if (seq == loadSeq && phraseView != null) {
                        phraseView.setText("状态加载失败（" + msg + "）· 点刷新重试");
                    }
                });
            }
        }).start();
    }

    /** POST /api/v1/pet/* — 互动成功后回写状态。 */
    private void postPet(String path, String body, String successToast) {
        if (childId <= 0) {
            Toast.makeText(this, "请先让家长登录并建档", Toast.LENGTH_SHORT).show();
            return;
        }
        final int seq = ++loadSeq;
        new Thread(() -> {
            try {
                String resp = ConfigSync.challengePost(this, path, body);
                JSONObject o = new JSONObject(resp);
                boolean ok = o.optBoolean("ok", false);
                final String phrase = o.optString("phrase", "");
                final JSONObject pet = o.optJSONObject("pet");
                final boolean limitReached = o.optBoolean("limit_reached", false);
                runOnUiThread(() -> {
                    if (seq != loadSeq) {
                        return;
                    }
                    if (!ok) {
                        Toast.makeText(this, "它好像没听懂，再试一次～", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (limitReached) {
                        Toast.makeText(this, phrase, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (pet != null) {
                        applyPet(pet);
                    } else if (!phrase.isEmpty()) {
                        phraseView.setText("“" + phrase + "”");
                        speakReply(phrase);
                    }
                    if (successToast != null) {
                        Toast.makeText(this, successToast, Toast.LENGTH_SHORT).show();
                    } else if (!phrase.isEmpty()) {
                        Toast.makeText(this, "“" + phrase + "”", Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (Exception e) {
                final String msg = e.getMessage() == null ? "网络错误" : e.getMessage();
                runOnUiThread(() -> {
                    if (seq == loadSeq) {
                        Toast.makeText(this, "没连上服务器（" + msg + "）", Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }).start();
    }

    /** 回包 pet 对象直接刷新（摸摸/聊天/休息都返回完整 pet）。 */
    private void applyPet(JSONObject pet) {
        form = pet.optInt("evolved", form);
        petView.setForm(form);
        nameView.setText(pet.optString("name", "小伙伴") + " · "
                + (form >= 1 && form <= 4 ? FORM_NAMES[form - 1] : "伙伴"));
        int level = pet.optInt("level", 1);
        int exp = pet.optInt("exp", 0);
        levelView.setText("Lv." + level + " · 经验 " + exp
                + " · 下一级还需 " + (20 - exp % 20));
        String phrase = pet.optString("phrase", "");
        if (!phrase.isEmpty()) {
            phraseView.setText("“" + phrase + "”");
            speakReply(phrase);
        }
        JSONObject attrs = pet.optJSONObject("attrs");
        if (attrs != null) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < ATTR_KEYS.length; i++) {
                if (i > 0) {
                    sb.append("   ");
                }
                sb.append(ATTR_LABELS[i]).append(" ").append(attrs.optInt(ATTR_KEYS[i], 0));
            }
            attrView.setText(sb.toString());
        }
        limitView.setText("今天陪聊 " + pet.optInt("talk_today", 0) + "/"
                + pet.optInt("talk_limit", 30) + "  ·  护眼休息 "
                + pet.optInt("rest_today", 0) + "/" + pet.optInt("rest_limit", 8));
    }
}
