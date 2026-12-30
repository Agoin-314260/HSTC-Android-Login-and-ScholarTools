package com.scholartools.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

public class MainActivity extends Activity {

    private static final int REQ_VPN = 100;
    private static final int REQ_NOTIFY = 101;
    private static final int REQ_STORAGE = 102;

    // 配色（iOS 风格）
    private static final int COLOR_BG = 0xFFF2F2F7;
    private static final int COLOR_CARD = 0xFFFFFFFF;
    private static final int COLOR_TEXT = 0xFF1C1C1E;
    private static final int COLOR_SUB = 0xFF8E8E93;
    private static final int COLOR_HINT = 0xFFAEAEB2;
    private static final int COLOR_PRIMARY = 0xFF007AFF;
    private static final int COLOR_PRIMARY_DARK = 0xFF0062CC;
    private static final int COLOR_GREEN = 0xFF22A85A;
    private static final int COLOR_GREEN_DARK = 0xFF1B8A49;
    private static final int COLOR_RED = 0xFFFF3B30;
    private static final int COLOR_RED_DARK = 0xFFD70015;
    private static final int COLOR_INPUT_BG = 0xFFF2F2F7;
    private static final int COLOR_SECONDARY_BG = 0xFFF2F2F7;

    // 状态条样式
    private static final int KIND_NEUTRAL = 0;
    private static final int KIND_OK = 1;
    private static final int KIND_WARN = 2;
    private static final int KIND_ERR = 3;

    private EditText accountInput;
    private EditText campusPwdInput;
    private EditText vpnPwdInput;
    private Button loginBtn;
    private TextView campusStatus;
    private Button panabitBtn;
    private TextView panabitStatus;
    private TextView statusText;
    private TextView certStatus;
    private Button toggleBtn;
    private CampusCredentialStore credStore;
    /** 登录进行中标记，防止重复点击 */
    private boolean loggingIn;
    private boolean vpnLoggingIn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(COLOR_BG);
        getWindow().setNavigationBarColor(COLOR_CARD);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIFY);
        }

        credStore = new CampusCredentialStore(this);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(COLOR_BG);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(20), dp(16), dp(12));
        scroll.addView(root);

        // ---------- 顶部：图标 + 标题 ----------
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(header);

        TextView logo = new TextView(this);
        logo.setText("S");
        logo.setTextSize(22);
        logo.setTypeface(Typeface.DEFAULT_BOLD);
        logo.setTextColor(Color.WHITE);
        logo.setGravity(Gravity.CENTER);
        GradientDrawable logoBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF5AC8FA, 0xFF007AFF});
        logoBg.setCornerRadius(dp(13));
        logo.setBackground(logoBg);
        header.addView(logo, new LinearLayout.LayoutParams(dp(46), dp(46)));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colLp.leftMargin = dp(12);
        header.addView(titleCol, colLp);

        TextView title = new TextView(this);
        title.setText("Scholar Tools");
        title.setTextSize(23);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(COLOR_TEXT);
        titleCol.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("校园网认证 · VPN 认证 · DNS 分流");
        subtitle.setTextSize(12);
        subtitle.setTextColor(COLOR_SUB);
        titleCol.addView(subtitle);

        // ---------- 一、校园网登录（含共用账号） ----------
        LinearLayout campusCard = card();
        campusCard.addView(cardTitleRow("校园网登录", "Dr.COM · rz.hstc.edu.cn"));

        accountInput = input("账号（学号，两种认证通用）",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        campusCard.addView(accountInput, inputParams());

        campusPwdInput = input("校园网密码（仅本机加密保存）",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        campusCard.addView(campusPwdInput, inputParams());

        loginBtn = primaryButton("登录校园网", COLOR_PRIMARY, COLOR_PRIMARY_DARK, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onCampusLogin();
            }
        });
        campusCard.addView(loginBtn, buttonParams(dp(10)));

        campusStatus = statusView("校园网：未登录", KIND_NEUTRAL);
        campusCard.addView(campusStatus, statusParams());
        root.addView(campusCard, cardParams());

        // ---------- 二、VPN 认证（Panabit） ----------
        LinearLayout panabitCard = card();
        panabitCard.addView(cardTitleRow("VPN 认证", "Panabit · rz1.hstc.edu.cn"));

        vpnPwdInput = input("VPN 认证密码（与校园网密码不同）",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        panabitCard.addView(vpnPwdInput, inputParams());

        // VPN 账号密码获取提示（账号为学号，密码来源见智慧韩师通知）
        TextView vpnHint = new TextView(this);
        vpnHint.setText("账号为学号；密码见智慧韩师通知「学术资源访问权限申请」：\n"
                + "审批通过后在 scholar.edu.cn 点「忘记密码」设置（与校园网密码不同）");
        vpnHint.setTextSize(12);
        vpnHint.setTextColor(COLOR_SUB);
        vpnHint.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams vpnHintLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vpnHintLp.topMargin = dp(6);
        panabitCard.addView(vpnHint, vpnHintLp);

        panabitBtn = primaryButton("登录 VPN 认证", COLOR_GREEN, COLOR_GREEN_DARK, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onPanabitLogin();
            }
        });
        panabitCard.addView(panabitBtn, buttonParams(dp(10)));

        panabitStatus = statusView("VPN 认证：未登录", KIND_NEUTRAL);
        panabitCard.addView(panabitStatus, statusParams());
        root.addView(panabitCard, cardParams());

        // ---------- 三、VPN 分流（独立开关 + 根证书） ----------
        LinearLayout vpnCard = card();
        vpnCard.addView(cardTitleRow("VPN 分流", "只接管 DNS 查询"));

        statusText = statusView("状态：未开启", KIND_NEUTRAL);
        vpnCard.addView(statusText, statusParams());

        toggleBtn = primaryButton("开启 VPN", COLOR_PRIMARY, COLOR_PRIMARY_DARK, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onToggle();
            }
        });
        vpnCard.addView(toggleBtn, buttonParams(dp(10)));

        certStatus = statusView("根证书：检测中…", KIND_NEUTRAL);
        vpnCard.addView(certStatus, statusParams());

        // 两个证书按钮并排，节省纵向空间
        LinearLayout certRow = new LinearLayout(this);
        certRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams certRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        certRowLp.topMargin = dp(8);
        Button cert1 = secondaryButton("安装证书 V1", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startCertGuide("scholar_ca_v1.pem", "scholar_ca_v1.crt", "V1（当前节点）");
            }
        });
        LinearLayout.LayoutParams half1 = new LinearLayout.LayoutParams(0, dp(42), 1f);
        half1.rightMargin = dp(4);
        certRow.addView(cert1, half1);
        Button cert2 = secondaryButton("安装证书 V2", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startCertGuide("scholar_ca_v2.pem", "scholar_ca_v2.crt", "V2（备用）");
            }
        });
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0, dp(42), 1f);
        half2.leftMargin = dp(4);
        certRow.addView(cert2, half2);
        vpnCard.addView(certRow, certRowLp);

        vpnCard.addView(textButton("清除已保存的账号密码", COLOR_RED, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                credStore.clear();
                accountInput.setText("");
                campusPwdInput.setText("");
                vpnPwdInput.setText("");
                Toast.makeText(MainActivity.this, "已清除保存的账号密码", Toast.LENGTH_SHORT).show();
            }
        }), textButtonParams());
        root.addView(vpnCard, cardParams());

        // ---------- 底部：赞赏码 + 反馈 / 开源 / 免责声明 / 电脑版 ----------
        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);

        ImageView reward = new ImageView(this);
        reward.setScaleType(ImageView.ScaleType.FIT_CENTER);
        try (InputStream is = getAssets().open("reward_qr.png")) {
            reward.setImageBitmap(BitmapFactory.decodeStream(is));
        } catch (Exception ignored) {
        }
        int qrSize = dp(70);
        footer.addView(reward, new LinearLayout.LayoutParams(qrSize, qrSize));

        LinearLayout linkCol = new LinearLayout(this);
        linkCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams linkColLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        linkColLp.leftMargin = dp(12);
        footer.addView(linkCol, linkColLp);

        TextView feedbackLink = linkTextView("赞赏支持 · GitHub 问题反馈", 12);
        feedbackLink.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openUrl("https://github.com/Agoin-314260/HSTC-Android-Login-and-ScholarTools/issues");
            }
        });
        linkCol.addView(feedbackLink);

        TextView repoLink = linkTextView("开源地址：github.com/Agoin-314260/\nHSTC-Android-Login-and-ScholarTools", 10);
        repoLink.setSingleLine(false);
        repoLink.setPadding(0, dp(4), 0, 0);
        repoLink.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openUrl("https://github.com/Agoin-314260/HSTC-Android-Login-and-ScholarTools");
            }
        });
        linkCol.addView(repoLink);

        LinearLayout linkRow = new LinearLayout(this);
        linkRow.setOrientation(LinearLayout.HORIZONTAL);
        linkRow.setPadding(0, dp(5), 0, 0);
        TextView disclaimerLink = linkTextView("免责声明", 11);
        disclaimerLink.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showDisclaimer();
            }
        });
        linkRow.addView(disclaimerLink);
        TextView linkSep = new TextView(this);
        linkSep.setText("  |  ");
        linkSep.setTextSize(11);
        linkSep.setTextColor(COLOR_HINT);
        linkRow.addView(linkSep);
        TextView pcLink = linkTextView("电脑版（Windows）", 11);
        pcLink.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openUrl("https://github.com/Agoin-314260/HSTC-Campus-Login-and-ScholarTools");
            }
        });
        linkRow.addView(pcLink);
        linkCol.addView(linkRow);

        LinearLayout.LayoutParams footerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        footerLp.topMargin = dp(10);
        root.addView(footer, footerLp);

        setContentView(scroll);

        // 回填已保存的账号密码
        final String savedAccount = credStore.loadAccount();
        final String[] savedCampus = credStore.loadCampus();
        final String savedVpnPwd = credStore.loadVpnPassword();
        if (savedAccount != null) {
            accountInput.setText(savedAccount);
        }
        if (savedCampus != null) {
            campusPwdInput.setText(savedCampus[1]);
        }
        if (savedVpnPwd != null) {
            vpnPwdInput.setText(savedVpnPwd);
        }

        // 打开 App 时自动登录（只做认证，不会开启 VPN）
        if (savedInstanceState == null) {
            if (savedCampus != null) {
                onCampusLogin();
            }
            if (savedAccount != null && savedVpnPwd != null) {
                onPanabitLogin();
            }
        }
    }

    // ---------- 样式辅助 ----------

    private int dp(float v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    private GradientDrawable rounded(int fillColor, int radiusDp, int strokeDp, int strokeColor) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(fillColor);
        g.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) {
            g.setStroke(dp(strokeDp), strokeColor);
        }
        return g;
    }

    private StateListDrawable pressedBg(int normalColor, int pressedColor, int radiusDp, int strokeDp, int strokeColor) {
        StateListDrawable sd = new StateListDrawable();
        sd.addState(new int[]{android.R.attr.state_pressed},
                rounded(pressedColor, radiusDp, strokeDp, strokeColor));
        sd.addState(new int[]{},
                rounded(normalColor, radiusDp, strokeDp, strokeColor));
        return sd;
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(COLOR_CARD, 16, 0, 0));
        card.setElevation(dp(0.8f));
        card.setPadding(dp(16), dp(12), dp(16), dp(12));
        return card;
    }

    private LinearLayout.LayoutParams cardParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        return lp;
    }

    /** 卡片标题行：左侧标题 + 右侧灰色说明 */
    private LinearLayout cardTitleRow(String text, String badge) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(15);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(COLOR_TEXT);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView b = new TextView(this);
        b.setText(badge);
        b.setTextSize(11);
        b.setTextColor(COLOR_SUB);
        row.addView(b);
        return row;
    }

    private EditText input(String hint, int inputType) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setSingleLine(true);
        et.setInputType(inputType);
        et.setTextSize(14);
        et.setTextColor(COLOR_TEXT);
        et.setHintTextColor(COLOR_HINT);
        et.setBackground(rounded(COLOR_INPUT_BG, 10, 0, 0));
        et.setPadding(dp(12), dp(10), dp(12), dp(10));
        return et;
    }

    private LinearLayout.LayoutParams inputParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        return lp;
    }

    private Button primaryButton(String text, final int normal, final int pressed, View.OnClickListener l) {
        final Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(Color.WHITE);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(pressedBg(normal, pressed, 11, 0, 0));
        b.setStateListAnimator(null);
        b.setGravity(Gravity.CENTER);
        b.setOnClickListener(l);
        return b;
    }

    private Button secondaryButton(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTextColor(COLOR_TEXT);
        b.setBackground(pressedBg(COLOR_SECONDARY_BG, 0xFFE5E5EA, 10, 0, 0));
        b.setStateListAnimator(null);
        b.setGravity(Gravity.CENTER);
        b.setOnClickListener(l);
        return b;
    }

    private Button textButton(String text, int color, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTextColor(color);
        b.setBackground(pressedBg(0x00000000, 0x14FF3B30, 10, 0, 0));
        b.setStateListAnimator(null);
        b.setGravity(Gravity.CENTER);
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout.LayoutParams buttonParams(int topMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        lp.topMargin = topMarginDp;
        return lp;
    }

    private LinearLayout.LayoutParams textButtonParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(34));
        lp.topMargin = dp(2);
        return lp;
    }

    /** 底部蓝色下划线链接文字 */
    private TextView linkTextView(String text, float sizeSp) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(sizeSp);
        tv.setTextColor(COLOR_PRIMARY);
        tv.setSingleLine(true);
        tv.getPaint().setFlags(tv.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
        return tv;
    }

    /** 用系统浏览器打开链接 */
    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            Toast.makeText(this, "没有可用的浏览器", Toast.LENGTH_SHORT).show();
        }
    }

    private TextView statusView(String text, int kind) {
        TextView tv = new TextView(this);
        tv.setTextSize(12);
        tv.setPadding(dp(10), dp(6), dp(10), dp(6));
        applyStatus(tv, text, kind);
        return tv;
    }

    private LinearLayout.LayoutParams statusParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        return lp;
    }

    /** 弹出免责声明与使用须知 */
    private void showDisclaimer() {
        String text = "1. 仅限学习与个人正常使用：本项目为个人学习网络编程与协议自动化而编写，仅供在遵守法律法规和学校校园网管理规定的前提下用于个人正常上网，"
                + "不得用于任何商业用途、非法用途或干扰校园网正常秩序的行为。\n\n"
                + "2. 非学校官方项目：本项目与韩山师范学院、校园网运营商及 Scholar 服务方均无任何关联，"
                + "不代表任何官方立场；涉及的接口、域名、证书等均来自公开登录页面与官方客户端，"
                + "若相关方要求可随时停止使用并删除。\n\n"
                + "3. 账号与密码安全：电脑版账号密码仅经 Windows DPAPI 加密（绑定本机当前 Windows 用户）"
                + "保存于本机注册表，手机版仅使用 Android Keystore AES-256-GCM 加密保存在本机；"
                + "两端均不收集、不上传任何数据。请自行妥善保管账号密码，遵守学校关于校园网账号使用的规定，"
                + "因账号外借、泄露、封禁等造成的后果由使用者自行承担。\n\n"
                + "4. 根证书提示（手机版）：为访问中转节点需手动信任内置的 Scholar Root CA v1/v2，"
                + "安装后访问相关中转站点时流量会经过中转节点，证书持有者具备解密相应流量的条件；"
                + "请自行确认是否接受这一风险，重要站点只用 HTTPS 访问，不使用时建议在系统设置中移除该证书。\n\n"
                + "5. 服务可用性：登录与分流依赖校园网认证网关（hscas CAS / 门户 rz.hstc.edu.cn）"
                + "、VPN 认证网关（Panabit / rz1.hstc.edu.cn）、第三方 DoH 接口（doh.scholar.work）"
                + "及中转节点，本项目不对其可用性、稳定性、准确性做任何承诺，认证协议、接口或校园网策略变更后可能随时失效。\n\n"
                + "6. 责任限制：本软件按“现状”提供，不附带任何明示或暗示的担保；因使用或无法使用本软件造成的任何直接或间接损失（包括但不限于网络中断、"
                + "账号异常、数据丢失、设备问题等），作者不承担任何责任。\n\n"
                + "7. 版权与致谢：部分流程与思路参考了 HexBlank/HSTC-campus-login-android、"
                + "原桌面端 Scholar Tools（scholartools.exe）及 ScholarTool 官方使用说明，"
                + "相关权利归各原作者所有；如涉及侵权，请联系删除。\n\n"
                + "使用本项目即表示您已阅读并同意以上声明；否则请勿下载、安装或使用。";
        new AlertDialog.Builder(this)
                .setTitle("免责声明与使用须知")
                .setMessage(text)
                .setPositiveButton("我知道了", null)
                .show();
    }

    private void applyStatus(TextView tv, String text, int kind) {
        int bg;
        int fg;
        switch (kind) {
            case KIND_OK:
                bg = 0xFFE7F8ED;
                fg = 0xFF1E8E3E;
                break;
            case KIND_WARN:
                bg = 0xFFFFF4E0;
                fg = 0xFFB25E00;
                break;
            case KIND_ERR:
                bg = 0xFFFFEBEA;
                fg = 0xFFD70015;
                break;
            default:
                bg = 0xFFF2F2F7;
                fg = 0xFF6E6E73;
                break;
        }
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setBackground(rounded(bg, 9, 0, 0));
    }

    private void applyToggleStyle(boolean on) {
        toggleBtn.setText(on ? "关闭 VPN" : "开启 VPN");
        toggleBtn.setBackground(pressedBg(on ? COLOR_RED : COLOR_PRIMARY,
                on ? COLOR_RED_DARK : COLOR_PRIMARY_DARK, 11, 0, 0));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        boolean on = ScholarVpnService.isRunning();
        applyStatus(statusText, on ? "状态：已开启（DNS 分流运行中）" : "状态：未开启",
                on ? KIND_OK : KIND_NEUTRAL);
        applyToggleStyle(on);
        refreshCertStatus();
    }

    // ---------- 根证书安装状态自动检测 ----------

    /** 读取系统 CA 信任库（AndroidCAStore，含用户手动安装的 CA），判断 v1/v2 是否已安装 */
    private void refreshCertStatus() {
        boolean v1 = false;
        boolean v2 = false;
        try {
            java.security.KeyStore ks = java.security.KeyStore.getInstance("AndroidCAStore");
            ks.load(null, null);
            java.util.Enumeration<String> aliases = ks.aliases();
            while (aliases.hasMoreElements()) {
                String alias = aliases.nextElement();
                java.security.cert.Certificate cert = ks.getCertificate(alias);
                if (cert instanceof java.security.cert.X509Certificate) {
                    String dn = ((java.security.cert.X509Certificate) cert)
                            .getSubjectX500Principal().getName();
                    if (dn.contains("Scholar Root CA v1")) {
                        v1 = true;
                    } else if (dn.contains("Scholar Root CA v2")) {
                        v2 = true;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        if (v1 && v2) {
            applyStatus(certStatus, "根证书：V1 已安装 · V2 已安装", KIND_OK);
        } else if (v1) {
            applyStatus(certStatus, "根证书：V1 已安装（V2 未安装，可选）", KIND_OK);
        } else if (v2) {
            applyStatus(certStatus, "根证书：V1 未安装 · V2 已安装", KIND_WARN);
        } else {
            applyStatus(certStatus, "根证书：未安装，点下方按钮按教程安装 V1", KIND_WARN);
        }
    }

    // ---------- 校园网登录（Dr.COM，CAS 统一认证） ----------

    private void onCampusLogin() {
        if (loggingIn) {
            return;
        }
        final String account = accountInput.getText().toString().trim();
        final String password = campusPwdInput.getText().toString();
        if (account.isEmpty() || password.isEmpty()) {
            Toast.makeText(this, "请先填写账号和校园网密码", Toast.LENGTH_SHORT).show();
            return;
        }
        credStore.saveCampus(account, password);
        loggingIn = true;
        loginBtn.setEnabled(false);
        loginBtn.setText("正在登录校园网…");
        applyStatus(campusStatus, "校园网：正在登录…", KIND_NEUTRAL);
        new Thread(new Runnable() {
            @Override
            public void run() {
                final CampusLogin.Result result = CampusLogin.login(MainActivity.this, account, password);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        loggingIn = false;
                        loginBtn.setEnabled(true);
                        loginBtn.setText("登录校园网");
                        if (result.status == CampusLogin.STATUS_SUCCESS
                                || result.status == CampusLogin.STATUS_ALREADY_ONLINE) {
                            applyStatus(campusStatus, "校园网：" + result.message, KIND_OK);
                        } else if (result.status == CampusLogin.STATUS_NOT_CAMPUS) {
                            applyStatus(campusStatus, "校园网：" + result.message, KIND_WARN);
                        } else {
                            applyStatus(campusStatus, "校园网登录失败：" + result.message, KIND_ERR);
                        }
                    }
                });
            }
        }).start();
    }

    // ---------- VPN 认证（Panabit 上网验证，rz1.hstc.edu.cn） ----------

    private void onPanabitLogin() {
        if (vpnLoggingIn) {
            return;
        }
        final String account = accountInput.getText().toString().trim();
        final String password = vpnPwdInput.getText().toString();
        if (account.isEmpty() || password.isEmpty()) {
            Toast.makeText(this, "请先填写账号和 VPN 认证密码", Toast.LENGTH_SHORT).show();
            return;
        }
        credStore.saveVpn(account, password);
        vpnLoggingIn = true;
        panabitBtn.setEnabled(false);
        panabitBtn.setText("正在登录 VPN 认证…");
        applyStatus(panabitStatus, "VPN 认证：正在登录…", KIND_NEUTRAL);
        new Thread(new Runnable() {
            @Override
            public void run() {
                final PanabitLogin.Result result = PanabitLogin.login(MainActivity.this, account, password);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        vpnLoggingIn = false;
                        panabitBtn.setEnabled(true);
                        panabitBtn.setText("登录 VPN 认证");
                        if (result.status == PanabitLogin.STATUS_SUCCESS) {
                            applyStatus(panabitStatus, "VPN 认证：" + result.message, KIND_OK);
                        } else {
                            applyStatus(panabitStatus, "VPN 认证失败：" + result.message, KIND_ERR);
                        }
                    }
                });
            }
        }).start();
    }

    // ---------- VPN 开关 ----------

    private void onToggle() {
        if (ScholarVpnService.isRunning()) {
            Intent stop = new Intent(this, ScholarVpnService.class);
            stop.setAction(ScholarVpnService.ACTION_STOP);
            startService(stop);
            statusText.postDelayed(new Runnable() {
                @Override
                public void run() {
                    refresh();
                }
            }, 200);
            return;
        }
        Intent prep = VpnService.prepare(this);
        if (prep != null) {
            startActivityForResult(prep, REQ_VPN);
        } else {
            startVpn();
        }
    }

    private void startVpn() {
        startForegroundService(new Intent(this, ScholarVpnService.class));
        toggleBtn.postDelayed(new Runnable() {
            @Override
            public void run() {
                refresh();
            }
        }, 400);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK) {
                startVpn();
            } else {
                Toast.makeText(this, "未授权 VPN，无法开启", Toast.LENGTH_SHORT).show();
            }
        }
    }

    // ---------- 根证书安装（导出到下载目录 + 步骤引导） ----------

    private void startCertGuide(String assetName, String fileName, String label) {
        if (Build.VERSION.SDK_INT < 29
                && checkSelfPermission("android.permission.WRITE_EXTERNAL_STORAGE") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.WRITE_EXTERNAL_STORAGE"}, REQ_STORAGE);
            Toast.makeText(this, "请先允许存储权限，再点一次安装根证书", Toast.LENGTH_LONG).show();
            return;
        }
        String savedAt = exportCert(assetName, fileName);
        String locationLine = savedAt != null
                ? "证书已保存到：" + savedAt + "\n\n"
                : "证书保存失败，请检查存储空间后重试。\n\n";
        String msg = locationLine
                + "安装步骤（小米 / Redmi）：\n"
                + "1. 点下方「打开安全设置」\n"
                + "2. 进入「加密与凭据」→「安装证书」→「CA 证书」\n"
                + "   （位置可能为：隐私与安全 → 安全 → 加密与凭据）\n"
                + "3. 按提示验证锁屏密码 / 指纹\n"
                + "4. 在文件列表里选择「下载」中的 " + fileName + "\n"
                + "5. 按提示确认安装即可，返回 App 会自动检测是否安装成功\n\n"
                + "提示：V1 用于当前节点，装好 V1 后 V2 可选。";
        new AlertDialog.Builder(this)
                .setTitle("安装根证书 " + label)
                .setMessage(msg)
                .setPositiveButton("打开安全设置", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        try {
                            startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS));
                        } catch (Exception e) {
                            try {
                                startActivity(new Intent(Settings.ACTION_SETTINGS));
                            } catch (Exception ignored) {
                            }
                        }
                    }
                })
                .setNegativeButton("知道了", null)
                .show();
    }

    /** 把 assets 里的 PEM 证书导出到“下载”目录，返回可读路径；失败返回 null */
    private String exportCert(String assetName, String fileName) {
        byte[] pem;
        try (InputStream is = getAssets().open(assetName)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            pem = bos.toByteArray();
        } catch (Exception e) {
            return null;
        }
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
                cv.put(MediaStore.Downloads.MIME_TYPE, "application/x-x509-ca-cert");
                cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri != null) {
                    OutputStream os = getContentResolver().openOutputStream(uri);
                    if (os != null) {
                        os.write(pem);
                        os.close();
                        return "下载/" + fileName;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        try {
            File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (!dir.exists()) {
                dir.mkdirs();
            }
            File f = new File(dir, fileName);
            FileOutputStream fos = new FileOutputStream(f);
            fos.write(pem);
            fos.close();
            return f.getAbsolutePath();
        } catch (Exception e) {
            return null;
        }
    }
}
