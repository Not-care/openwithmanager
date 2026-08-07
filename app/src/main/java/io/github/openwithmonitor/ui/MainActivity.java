package io.github.openwithmonitor.ui;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import io.github.openwithmonitor.R;
import io.github.openwithmonitor.BuildConfig;
import io.github.openwithmonitor.control.ComponentController;
import io.github.openwithmonitor.control.ModuleReloader;
import io.github.openwithmonitor.model.CandidateActivity;
import io.github.openwithmonitor.model.CaptureSession;
import io.github.openwithmonitor.model.OpenWithScenario;
import io.github.openwithmonitor.provider.CaptureProvider;
import io.github.openwithmonitor.provider.DiagnosticApkProvider;
import io.github.openwithmonitor.store.CaptureDatabase;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

public final class MainActivity extends Activity {
    private static final int REQUEST_NOTIFICATIONS = 101;
    private static final int REQUEST_EXPORT = 102;
    private static final int REQUEST_SELF_TEST = 103;
    private static final int HISTORY_BATCH_SIZE = 30;
    private static final int RECOVERY_BATCH_SIZE = 25;
    private static final long SEARCH_RENDER_DELAY_MS = 180L;
    private static final String KEY_SELF_TEST_STARTED_AT = "self_test_started_at";
    private static final String KEY_SELF_TEST_KIND = "self_test_kind";
    private static final SimpleDateFormat DATE_TIME =
            new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA);
    private static final SimpleDateFormat FILE_TIME =
            new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT);

    private CaptureDatabase database;
    private SharedPreferences settings;
    private LinearLayout pageRoot;
    private LinearLayout historyContainer;
    private ScrollView historyScroll;
    private TextView statusText;
    private TextView resultCountText;
    private Button disabledComponentsButton;
    private LinearLayout categoryTabs;
    private EditText searchInput;
    private final List<CaptureSession> sessions = new ArrayList<>();
    private final Set<Long> expandedSessions = new HashSet<>();
    private final Map<String, Drawable.ConstantState> activityIconCache = new HashMap<>();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable historySearchRender = () -> {
        historyVisibleLimit = HISTORY_BATCH_SIZE;
        renderHistory();
    };
    private String pendingExportText;
    private long focusedSessionId = -1L;
    private boolean diagnosticCollectionRunning;
    private int historyLoadGeneration;
    private int historyVisibleLimit = HISTORY_BATCH_SIZE;
    private int disabledComponentCount;
    private String selectedGroup = OpenWithScenario.ALL;
    private final List<View> mainPages = new ArrayList<>();
    private final List<LinearLayout> navigationItems = new ArrayList<>();
    private final List<ImageView> navigationIcons = new ArrayList<>();
    private final List<TextView> navigationLabels = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        database = new CaptureDatabase(this);
        settings = getSharedPreferences(CaptureProvider.SETTINGS_NAME, MODE_PRIVATE);
        focusedSessionId = getIntent().getLongExtra(CaptureProvider.EXTRA_SESSION_ID, -1L);
        if (focusedSessionId > 0) {
            expandedSessions.add(focusedSessionId);
        }
        buildInterface();
        requestNotificationPermissionIfNeeded();
    }

    @Override
    protected void onResume() {
        super.onResume();
        reloadHistory();
        long selfTestStartedAt = settings.getLong(KEY_SELF_TEST_STARTED_AT, 0L);
        if (selfTestStartedAt > 0L
                && System.currentTimeMillis() - selfTestStartedAt > 800L) {
            finishPendingSelfTest();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        focusedSessionId = intent.getLongExtra(CaptureProvider.EXTRA_SESSION_ID, -1L);
        if (focusedSessionId > 0) {
            expandedSessions.add(focusedSessionId);
        }
        showPage(0);
        reloadHistory();
    }

    private void buildInterface() {
        getWindow().setStatusBarColor(getColor(R.color.app_background));
        getWindow().setNavigationBarColor(getColor(R.color.app_surface_container));
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);

        pageRoot = new LinearLayout(this);
        pageRoot.setOrientation(LinearLayout.VERTICAL);
        pageRoot.setBackgroundColor(getColor(R.color.app_background));
        pageRoot.setPadding(0, 0, 0, 0);
        applySystemBarInsets(pageRoot, 0);

        FrameLayout content = new FrameLayout(this);
        content.setPadding(dp(16), 0, dp(16), 0);
        View managerPage = buildManagerPage();
        View logPage = buildLogPage();
        View settingsPage = buildSettingsPage();
        View aboutPage = buildAboutPage();
        mainPages.add(managerPage);
        mainPages.add(logPage);
        mainPages.add(settingsPage);
        mainPages.add(aboutPage);
        for (View page : mainPages) {
            content.addView(page, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        pageRoot.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        pageRoot.addView(buildBottomNavigation(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(72)));

        setContentView(pageRoot);
        showPage(0);
    }

    private View buildManagerPage() {
        ScrollView managerScroll = new ScrollView(this);
        managerScroll.setFillViewport(true);
        managerScroll.setClipToPadding(false);
        managerScroll.setPadding(0, 0, 0, dp(16));
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        managerScroll.addView(content, matchWrap());
        content.addView(pageHeader("组件管理", "查看打开方式候选项，逐项关闭或恢复 Activity"));

        LinearLayout statusPanel = new LinearLayout(this);
        statusPanel.setOrientation(LinearLayout.HORIZONTAL);
        statusPanel.setGravity(Gravity.CENTER_VERTICAL);
        statusPanel.setPadding(dp(14), dp(10), dp(12), dp(10));
        statusPanel.setBackground(rippleBackground(
                getColor(R.color.app_primary_soft), Color.TRANSPARENT, 8,
                getColor(R.color.app_primary)));
        statusPanel.setClickable(true);
        statusPanel.setFocusable(true);
        statusPanel.setOnClickListener(view -> showDiagnostics());
        TextView statusDot = text("●", 10, R.color.app_primary, false);
        statusDot.setGravity(Gravity.CENTER);
        statusPanel.addView(statusDot, new LinearLayout.LayoutParams(dp(22), dp(32)));
        statusText = text("等待首次捕获", 13, R.color.app_primary_dark, true);
        statusText.setPadding(dp(4), 0, dp(8), 0);
        statusPanel.addView(statusText, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView statusArrow = iconView(R.drawable.ic_chevron_right,
                getColor(R.color.app_primary_dark), 20);
        statusPanel.addView(statusArrow, new LinearLayout.LayoutParams(dp(32), dp(32)));
        content.addView(statusPanel, matchWrap());

        LinearLayout quickActions = new LinearLayout(this);
        quickActions.setOrientation(LinearLayout.HORIZONTAL);
        quickActions.setPadding(0, dp(6), 0, dp(4));
        Button selfTestButton = compactButton("打开页测试");
        applyButtonIcon(selfTestButton, R.drawable.ic_nav_manage,
                getColor(R.color.app_primary_dark));
        selfTestButton.setOnClickListener(view -> showSelfTestMenu());
        quickActions.addView(quickActionGroup(selfTestButton, "打开页测试",
                        "选择一种文件类型并唤起系统打开方式页面。返回本应用后只保存记录，不自动显示结果。"),
                new LinearLayout.LayoutParams(0, dp(56), 1f));
        disabledComponentsButton = compactButton("组件恢复");
        applyButtonIcon(disabledComponentsButton, R.drawable.ic_nav_settings,
                getColor(R.color.app_primary_dark));
        disabledComponentsButton.setOnClickListener(view -> showDisabledComponents());
        LinearLayout.LayoutParams disabledParams = new LinearLayout.LayoutParams(0, dp(56), 1f);
        disabledParams.setMarginStart(dp(8));
        quickActions.addView(quickActionGroup(disabledComponentsButton, "组件恢复",
                "集中查看由本应用关闭的 Activity，可按应用图标和组件名称逐项恢复启用。"), disabledParams);
        content.addView(quickActions, matchWrap());

        searchInput = new EditText(this);
        searchInput.setSingleLine(true);
        searchInput.setHint("搜索应用名、包名、Activity 或 Intent");
        searchInput.setTextSize(15);
        searchInput.setTextColor(getColor(R.color.app_text));
        searchInput.setHintTextColor(getColor(R.color.app_text_secondary));
        searchInput.setBackground(roundedBackground(
                getColor(R.color.app_surface_container_high), Color.TRANSPARENT, 28));
        Drawable searchIcon = getDrawable(R.drawable.ic_search).mutate();
        searchIcon.setTint(getColor(R.color.app_text_secondary));
        searchInput.setCompoundDrawablesWithIntrinsicBounds(searchIcon, null, null, null);
        searchInput.setCompoundDrawablePadding(dp(10));
        searchInput.setPadding(dp(16), 0, dp(16), 0);
        LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        searchParams.setMargins(0, dp(12), 0, dp(10));
        content.addView(searchInput, searchParams);
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                uiHandler.removeCallbacks(historySearchRender);
                uiHandler.postDelayed(historySearchRender, SEARCH_RENDER_DELAY_MS);
            }
            @Override public void afterTextChanged(Editable s) { }
        });

        HorizontalScrollView categoryScroll = new HorizontalScrollView(this);
        categoryScroll.setHorizontalScrollBarEnabled(false);
        categoryScroll.setFillViewport(false);
        categoryTabs = new LinearLayout(this);
        categoryTabs.setOrientation(LinearLayout.HORIZONTAL);
        categoryTabs.setGravity(Gravity.CENTER_VERTICAL);
        categoryScroll.addView(categoryTabs, wrapWrap());
        content.addView(categoryScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));

        LinearLayout resultHeader = new LinearLayout(this);
        resultHeader.setOrientation(LinearLayout.HORIZONTAL);
        resultHeader.setGravity(Gravity.CENTER_VERTICAL);
        resultCountText = text("0 条记录", 12, R.color.app_text_secondary, false);
        resultHeader.addView(resultCountText, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button exportButton = compactIconButton(R.drawable.ic_download,
                getColor(R.color.app_primary_dark), "导出当前分类记录");
        exportButton.setOnClickListener(view -> beginExport());
        resultHeader.addView(exportButton, new LinearLayout.LayoutParams(dp(44), dp(44)));
        Button clearButton = compactIconButton(R.drawable.ic_delete,
                getColor(R.color.app_error), "清空当前分类记录");
        clearButton.setTextColor(getColor(R.color.app_error));
        clearButton.setBackground(rippleBackground(
                Color.TRANSPARENT, Color.TRANSPARENT, 22,
                getColor(R.color.app_error)));
        clearButton.setOnClickListener(view -> confirmClear());
        resultHeader.addView(clearButton, new LinearLayout.LayoutParams(dp(44), dp(44)));
        content.addView(resultHeader, matchWrap());

        historyScroll = managerScroll;
        historyContainer = new LinearLayout(this);
        historyContainer.setOrientation(LinearLayout.VERTICAL);
        content.addView(historyContainer, matchWrap());
        return managerScroll;
    }

    private View buildLogPage() {
        LinearLayout content = verticalPageContent();
        content.addView(pageHeader("日志", "先看错误摘要，需要排障时再进入调试功能"));
        content.addView(sectionTitle("错误日志", "优先查看这里，普通使用不需要读取系统原始日志"));
        content.addView(actionRow("错误日志", "模块错误、捕获失败和组件控制失败", "查看",
                view -> showTextReport("错误日志", buildUserLogReport(true), true)));
        content.addView(actionRow("全部日志", "捕获记录、组件操作和运行结果摘要", "查看",
                view -> showTextReport("全部日志", buildUserLogReport(false), true)));
        content.addView(actionRow("当前运行状态", "入口、进程、选择器与最近捕获状态", "查看",
                view -> showDiagnostics()));
        content.addView(sectionTitle("调试功能", "高级诊断默认隐藏，不影响日常使用"));
        content.addView(actionRow("调试功能", "Hook 时间线、组件原始命令和系统模块日志", "进入",
                view -> showDebugMenu()));
        return scrollPage(content);
    }

    private View buildSettingsPage() {
        LinearLayout content = verticalPageContent();
        content.addView(pageHeader("设置", "调整记录、隐私、通知和模块刷新方式"));
        content.addView(sectionTitle("记录设置", "控制隐私、通知和历史保留数量"));

        Switch rawUriSwitch = settingSwitch(
                getString(R.string.store_raw_uri), "关闭时会隐藏 URI 参数和片段",
                settings.getBoolean(CaptureProvider.KEY_STORE_RAW_URI, false));
        rawUriSwitch.setOnCheckedChangeListener((button, checked) -> {
            settings.edit().putBoolean(CaptureProvider.KEY_STORE_RAW_URI, checked).apply();
            Toast.makeText(this, checked ? "将保存完整 URI" : "URI 参数将在落盘前隐藏",
                    Toast.LENGTH_SHORT).show();
        });
        content.addView(rawUriSwitch, matchWrap());

        Switch notificationSwitch = settingSwitch(
                "捕获完成通知", "发现新的候选列表后发送安静通知",
                settings.getBoolean(CaptureProvider.KEY_NOTIFICATIONS_ENABLED, true));
        notificationSwitch.setOnCheckedChangeListener((button, checked) -> {
            settings.edit().putBoolean(CaptureProvider.KEY_NOTIFICATIONS_ENABLED, checked).apply();
            if (checked) {
                requestNotificationPermissionIfNeeded();
            }
        });
        content.addView(notificationSwitch, matchWrap());

        content.addView(actionRow("历史记录上限",
                "当前保留 " + settings.getInt(CaptureProvider.KEY_MAXIMUM_ROWS, 200) + " 条",
                "设置", view -> chooseMaximumRows()));

        content.addView(sectionTitle("模块刷新", "更新 APK 后通常只需重载选择器进程"));
        content.addView(actionRow("免重启刷新模块",
                "停止选择器与安装器进程，完成后可运行安装页测试",
                "重载", view -> reloadModuleAndTest()));
        return scrollPage(content);
    }

    private View buildAboutPage() {
        LinearLayout content = verticalPageContent();
        content.addView(pageHeader("关于", "版本、设备环境与本地数据说明"));
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_launcher);
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(64), dp(64));
        iconParams.gravity = Gravity.CENTER_HORIZONTAL;
        iconParams.setMargins(0, dp(8), 0, dp(8));
        content.addView(icon, iconParams);
        TextView name = text("打开方式管理", 20, R.color.app_text, true);
        name.setGravity(Gravity.CENTER);
        content.addView(name, matchWrap());
        TextView version = text("版本 " + BuildConfig.VERSION_NAME + " ("
                + BuildConfig.VERSION_CODE + ")", 13, R.color.app_text_secondary, false);
        version.setGravity(Gravity.CENTER);
        version.setPadding(0, dp(2), 0, dp(18));
        content.addView(version, matchWrap());
        content.addView(infoBlock("设备环境", Build.MANUFACTURER + " " + Build.MODEL
                + "\nAndroid " + Build.VERSION.RELEASE + " · API " + Build.VERSION.SDK_INT));
        content.addView(infoBlock("模块用途",
                "记录系统打开方式选择器中的候选 Activity，并通过 Root 单独关闭或恢复组件。"));
        content.addView(infoBlock("数据位置",
                "捕获历史、设置与组件恢复清单只保存在本机应用数据中。"));
        Button copyEnvironment = compactButton("复制版本与设备信息");
        applyButtonIcon(copyEnvironment, R.drawable.ic_nav_info,
                getColor(R.color.app_primary_dark));
        copyEnvironment.setOnClickListener(view -> copyText("打开方式管理环境",
                "打开方式管理 " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")\n"
                        + Build.MANUFACTURER + " " + Build.MODEL + "\nAndroid "
                        + Build.VERSION.RELEASE + " / API " + Build.VERSION.SDK_INT));
        content.addView(copyEnvironment, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        return scrollPage(content);
    }

    private View buildBottomNavigation() {
        LinearLayout navigation = new LinearLayout(this);
        navigation.setOrientation(LinearLayout.HORIZONTAL);
        navigation.setGravity(Gravity.CENTER);
        navigation.setPadding(dp(8), dp(3), dp(8), dp(3));
        navigation.setBackgroundColor(getColor(R.color.app_surface_container));
        String[] labels = {"管理", "日志", "设置", "关于"};
        int[] icons = {R.drawable.ic_nav_manage, R.drawable.ic_nav_logs,
                R.drawable.ic_nav_settings, R.drawable.ic_nav_info};
        for (int index = 0; index < labels.length; index++) {
            final int pageIndex = index;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(dp(4), dp(2), dp(4), 0);
            item.setClickable(true);
            item.setFocusable(true);
            item.setContentDescription(labels[index]);
            item.setOnClickListener(view -> showPage(pageIndex));
            ImageView icon = iconView(icons[index], getColor(R.color.app_text_secondary), 22);
            icon.setPadding(dp(20), dp(5), dp(20), dp(5));
            item.addView(icon, new LinearLayout.LayoutParams(dp(64), dp(32)));
            TextView label = text(labels[index], 11, R.color.app_text_secondary, false);
            label.setGravity(Gravity.CENTER);
            item.addView(label, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(20)));
            navigationItems.add(item);
            navigationIcons.add(icon);
            navigationLabels.add(label);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(58), 1f);
            params.setMargins(dp(2), 0, dp(2), 0);
            navigation.addView(item, params);
        }
        return navigation;
    }

    private void showPage(int selectedIndex) {
        for (int index = 0; index < mainPages.size(); index++) {
            boolean selected = index == selectedIndex;
            mainPages.get(index).setVisibility(selected ? View.VISIBLE : View.GONE);
            int foreground = getColor(selected ? R.color.app_primary_dark : R.color.app_text_secondary);
            LinearLayout item = navigationItems.get(index);
            item.setBackground(rippleBackground(
                    getColor(R.color.app_surface_container), Color.TRANSPARENT, 8,
                    getColor(R.color.app_primary)));
            ImageView icon = navigationIcons.get(index);
            icon.setColorFilter(foreground);
            icon.setBackground(roundedBackground(
                    getColor(selected ? R.color.app_primary_soft : R.color.app_surface_container),
                    Color.TRANSPARENT, 20));
            TextView label = navigationLabels.get(index);
            label.setTextColor(foreground);
            label.setTypeface(Typeface.DEFAULT, selected ? Typeface.BOLD : Typeface.NORMAL);
        }
    }

    private View pageHeader(String title, String subtitle) {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(0, dp(22), 0, dp(18));
        header.addView(text(title, 28, R.color.app_text, true), matchWrap());
        TextView summary = text(subtitle, 14, R.color.app_text_secondary, false);
        summary.setPadding(0, dp(5), 0, 0);
        summary.setLineSpacing(0f, 1.08f);
        header.addView(summary, matchWrap());
        return header;
    }

    private LinearLayout verticalPageContent() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, 0, 0, dp(16));
        return content;
    }

    private View scrollPage(LinearLayout content) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.addView(content, matchWrap());
        return scroll;
    }

    private View sectionTitle(String title, String summary) {
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setPadding(dp(4), dp(18), dp(4), dp(8));
        block.addView(text(title, 14, R.color.app_primary_dark, true), matchWrap());
        TextView detail = text(summary, 12, R.color.app_text_secondary, false);
        detail.setPadding(0, dp(2), 0, 0);
        block.addView(detail, matchWrap());
        return block;
    }

    private View actionRow(
            String title, String summary, String action, View.OnClickListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(10), dp(4), dp(10));
        row.setBackground(rippleBackground(
                getColor(R.color.app_background), Color.TRANSPARENT, 8,
                getColor(R.color.app_primary)));
        row.setClickable(true);
        row.setFocusable(true);
        row.setContentDescription(title + "，" + summary + "，" + action);
        row.setOnClickListener(listener);
        ImageView leading = new ImageView(this);
        leading.setImageResource(featureIcon(title));
        leading.setColorFilter(getColor(R.color.app_primary_dark));
        leading.setPadding(dp(8), dp(8), dp(8), dp(8));
        LinearLayout.LayoutParams leadingParams = new LinearLayout.LayoutParams(dp(36), dp(36));
        leadingParams.setMarginEnd(dp(10));
        row.addView(leading, leadingParams);
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.addView(text(title, 14, R.color.app_text, true), matchWrap());
        TextView description = text(summary, 12, R.color.app_text_secondary, false);
        description.setPadding(0, dp(2), dp(8), 0);
        labels.addView(description, matchWrap());
        row.addView(labels, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button information = informationButton(title, featureExplanation(title, summary));
        row.addView(information, new LinearLayout.LayoutParams(dp(36), dp(36)));
        ImageView arrow = iconView(R.drawable.ic_chevron_right,
                getColor(R.color.app_text_secondary), 20);
        row.addView(arrow, new LinearLayout.LayoutParams(dp(28), dp(36)));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, 0, 0, dp(2));
        row.setLayoutParams(params);
        row.setMinimumHeight(dp(64));
        return row;
    }

    private View quickActionGroup(
            Button action, String title, String explanation) {
        LinearLayout group = new LinearLayout(this);
        group.setOrientation(LinearLayout.HORIZONTAL);
        group.setGravity(Gravity.CENTER_VERTICAL);
        group.setPadding(dp(2), dp(2), dp(2), dp(2));
        group.setBackground(roundedBackground(
                getColor(R.color.app_surface_container), Color.TRANSPARENT, 8));
        action.setBackground(rippleBackground(
                Color.TRANSPARENT, Color.TRANSPARENT, 8, getColor(R.color.app_primary)));
        group.addView(action, new LinearLayout.LayoutParams(0, dp(52), 1f));
        group.addView(informationButton(title, explanation),
                new LinearLayout.LayoutParams(dp(40), dp(40)));
        return group;
    }

    private Button informationButton(String title, String explanation) {
        Button button = compactButton("");
        applyButtonIcon(button, R.drawable.ic_nav_info, getColor(R.color.app_primary_dark));
        button.setCompoundDrawablePadding(0);
        button.setPadding(dp(8), 0, dp(8), 0);
        button.setContentDescription("查看" + title + "说明");
        button.setTooltipText("功能说明");
        button.setBackground(rippleBackground(
                Color.TRANSPARENT, Color.TRANSPARENT, 18,
                getColor(R.color.app_primary)));
        button.setOnClickListener(view -> new AlertDialog.Builder(this)
                .setTitle(title + "说明")
                .setMessage(explanation)
                .setPositiveButton("知道了", null)
                .show());
        return button;
    }

    private int featureIcon(String title) {
        switch (title) {
            case "错误日志":
            case "全部日志":
            case "当前运行状态":
            case "调试功能":
                return R.drawable.ic_nav_logs;
            case "历史记录上限":
            case "免重启刷新模块":
                return R.drawable.ic_nav_settings;
            default:
                return R.drawable.ic_nav_info;
        }
    }

    private String featureExplanation(String title, String summary) {
        switch (title) {
            case "错误日志":
                return "只汇总普通用户需要处理的问题：模块错误、捕获失败、权限异常和组件控制失败。"
                        + "没有错误时会明确显示当前没有发现错误。";
            case "全部日志":
                return "按时间汇总捕获记录、候选数量、选择器来源和组件操作结果。"
                        + "它不包含系统原始噪声，适合导出后进行日常留档。";
            case "当前运行状态":
                return "显示当前 Hook 是否进入选择器进程、最近一次捕获时间和候选数量。"
                        + "自检时没有新的进程入口回调并不代表失败，只要 Activity 回调和捕获成功即可。";
            case "调试功能":
                return "集中放置面向排障的高级信息，包括 Hook 事件时间线、Root 命令详情和系统日志。"
                        + "普通使用无需进入此处。";
            case "运行状态":
                return "汇总 LSPosed 模块入口、选择器 Activity、最近捕获和错误信息。"
                        + "当记录为空或模块更新后未生效时，优先查看此项并导出诊断文件。";
            case "注入事件":
                return "按时间列出选择器进程回调、Activity 创建、恢复和候选捕获事件。"
                        + "它只记录最近一次打开页测试，便于判断问题发生在哪一步。";
            case "组件操作日志":
                return "保存每次关闭或恢复 Activity 时执行的 Root 命令、退出码和系统验证状态。"
                        + "这里只删除日志，不会改变组件当前状态。";
            case "系统模块日志":
                return "通过 Root 读取 logcat 与 LSPosed 日志，并筛选本模块、系统选择器相关内容。"
                        + "日志较长时可直接导出 TXT。";
            case "清空组件操作日志":
                return "清除组件控制命令的历史文本。已关闭组件仍会保留在组件恢复页中，"
                        + "不会被自动启用。";
            case "历史记录上限":
                return "限制数据库最多保留的捕获记录数量。超过上限后会自动删除最旧记录，"
                        + "不会影响已关闭组件清单。";
            case "免重启刷新模块":
                return "更新模块 APK 后，用 Root 停止独立的系统选择器和安装器进程。"
                        + "下次打开文件时 LSPosed 会重新注入新版模块；若设备使用 system_server"
                        + " 承载选择器或修改了作用域，仍可能需要软重启。";
            default:
                return summary;
        }
    }

    private Switch settingSwitch(String title, String summary, boolean checked) {
        Switch toggle = new Switch(this);
        String content = title + "\n" + summary;
        SpannableString styled = new SpannableString(content);
        styled.setSpan(new StyleSpan(Typeface.BOLD), 0, title.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        styled.setSpan(new ForegroundColorSpan(getColor(R.color.app_text_secondary)),
                title.length() + 1, content.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        styled.setSpan(new RelativeSizeSpan(0.86f), title.length() + 1, content.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        toggle.setText(styled);
        toggle.setTextSize(14);
        toggle.setTextColor(getColor(R.color.app_text));
        toggle.setGravity(Gravity.CENTER_VERTICAL);
        toggle.setLetterSpacing(0f);
        toggle.setChecked(checked);
        toggle.setPadding(dp(8), dp(8), dp(8), dp(8));
        toggle.setBackground(rippleBackground(
                getColor(R.color.app_background), Color.TRANSPARENT, 8,
                getColor(R.color.app_primary)));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(68));
        params.setMargins(0, 0, 0, dp(2));
        toggle.setLayoutParams(params);
        return toggle;
    }

    private View infoBlock(String title, String value) {
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setPadding(dp(12), dp(11), dp(12), dp(11));
        block.setBackground(roundedBackground(
                getColor(R.color.app_surface_container), Color.TRANSPARENT, 8));
        block.addView(text(title, 13, R.color.app_text, true), matchWrap());
        TextView detail = text(value, 13, R.color.app_text_secondary, false);
        detail.setPadding(0, dp(3), 0, 0);
        detail.setTextIsSelectable(true);
        block.addView(detail, matchWrap());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, 0, 0, dp(6));
        block.setLayoutParams(params);
        return block;
    }

    private void applySystemBarInsets(View root, int horizontalPadding) {
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            int top;
            int bottom;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                top = bars.top;
                bottom = bars.bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
            }
            view.setPadding(horizontalPadding, top, horizontalPadding, bottom);
            return insets;
        });
    }

    private void reloadHistory() {
        int generation = ++historyLoadGeneration;
        historyVisibleLimit = HISTORY_BATCH_SIZE;
        if (resultCountText != null) {
            resultCountText.setText("正在加载记录…");
        }
        new Thread(() -> {
            List<CaptureSession> loadedSessions = database.list(200);
            int loadedDisabledCount = ComponentController.rememberedDisabled(this).size();
            runOnUiThread(() -> {
                if (generation != historyLoadGeneration || isFinishing() || isDestroyed()) {
                    return;
                }
                sessions.clear();
                sessions.addAll(loadedSessions);
                disabledComponentCount = loadedDisabledCount;
                updateStatus();
                renderGroupTabs();
                renderHistory();
            });
        }, "OpenWithMonitor-history-load").start();
    }

    private void renderGroupTabs() {
        if (categoryTabs == null) {
            return;
        }
        categoryTabs.removeAllViews();
        ArrayList<String> groups = new ArrayList<>();
        groups.add(OpenWithScenario.ALL);
        for (OpenWithScenario scenario : OpenWithScenario.values()) {
            if (countGroup(scenario.id) > 0) {
                groups.add(scenario.id);
            }
        }
        if (countGroup(OpenWithScenario.OTHER) > 0) {
            groups.add(OpenWithScenario.OTHER);
        }
        if (!groups.contains(selectedGroup)) {
            selectedGroup = OpenWithScenario.ALL;
        }
        for (String group : groups) {
            int count = OpenWithScenario.ALL.equals(group) ? sessions.size() : countGroup(group);
            boolean selected = group.equals(selectedGroup);
            Button tab = compactButton(OpenWithScenario.labelFor(group) + " " + count);
            tab.setTextColor(getColor(selected ? R.color.app_primary_dark : R.color.app_text_secondary));
            tab.setBackground(rippleBackground(
                    getColor(selected ? R.color.app_primary_soft : R.color.app_surface_container),
                    getColor(selected ? R.color.app_primary : R.color.app_divider), 8,
                    getColor(R.color.app_primary)));
            tab.setTypeface(Typeface.DEFAULT, selected ? Typeface.BOLD : Typeface.NORMAL);
            tab.setOnClickListener(view -> {
                selectedGroup = group;
                historyVisibleLimit = HISTORY_BATCH_SIZE;
                renderGroupTabs();
                renderHistory();
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
            params.setMarginEnd(dp(6));
            categoryTabs.addView(tab, params);
        }
    }

    private int countGroup(String group) {
        int count = 0;
        for (CaptureSession session : sessions) {
            if (group.equals(session.group)) {
                count++;
            }
        }
        return count;
    }

    private void updateStatus() {
        long lastCapture = settings.getLong(CaptureProvider.KEY_LAST_CAPTURE, 0L);
        long lastPing = settings.getLong(CaptureProvider.KEY_LAST_PING, 0L);
        String source = settings.getString(CaptureProvider.KEY_LAST_SOURCE, "");
        if (lastCapture <= 0L) {
            if (lastPing > 0L) {
                String hookPackage = settings.getString(
                        CaptureProvider.KEY_LAST_PING_PACKAGE, "未知进程");
                statusText.setText(getString(R.string.status_hook_loaded, hookPackage));
            } else {
                statusText.setText(R.string.status_waiting);
            }
            statusText.setTextColor(getColor(R.color.app_warning));
            return;
        }
        String formattedTime = DATE_TIME.format(new Date(lastCapture));
        statusText.setText(source == null || source.isEmpty()
                ? getString(R.string.status_working, formattedTime)
                : getString(R.string.status_working_source, formattedTime, source));
        statusText.setTextColor(getColor(R.color.app_primary));
    }

    private void showDiagnostics() {
        String report = buildDiagnosticsReport();
        new AlertDialog.Builder(this)
                .setTitle("运行状态")
                .setMessage(report)
                .setNegativeButton("关闭", null)
                .setNeutralButton("导出 TXT", (dialog, which) ->
                        beginDiagnosticExport(report))
                .setPositiveButton("复制诊断", (dialog, which) ->
                        copyText("打开方式管理诊断", report))
                .show();
    }

    private void showTextReport(String title, String report, boolean allowExport) {
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(report)
                .setNegativeButton("关闭", null)
                .setPositiveButton("复制", (dialog, which) -> copyText(title, report));
        if (allowExport) {
            builder.setNeutralButton("导出 TXT", (dialog, which) ->
                    beginDiagnosticExport(report));
        }
        builder.show();
    }

    private void showComponentOperationLog() {
        String report = "组件操作日志\n\n" + ComponentController.operationLog(this);
        showTextReport("组件操作日志", report, true);
    }

    private void showDebugMenu() {
        String[] items = {"Hook 事件时间线", "组件原始操作日志", "读取系统模块日志",
                "运行状态诊断", "清空组件操作日志"};
        new AlertDialog.Builder(this)
                .setTitle("调试功能")
                .setItems(items, (dialog, which) -> {
                    switch (which) {
                        case 0:
                            showTextReport("Hook 事件时间线", buildDiagnosticTimeline(), true);
                            break;
                        case 1:
                            showComponentOperationLog();
                            break;
                        case 2:
                            collectRootLogsAndShow(false);
                            break;
                        case 3:
                            showDiagnostics();
                            break;
                        case 4:
                            confirmClearComponentLog();
                            break;
                        default:
                            break;
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private String buildUserLogReport(boolean errorsOnly) {
        StringBuilder report = new StringBuilder("打开方式管理日志\n")
                .append("生成时间：").append(DATE_TIME.format(new Date())).append("\n\n");
        int count = 0;
        String lastError = settings.getString(CaptureProvider.KEY_LAST_ERROR, "");
        long lastErrorTime = settings.getLong(CaptureProvider.KEY_LAST_ERROR_TIME, 0L);
        if (!lastError.isEmpty()) {
            report.append("错误 · ").append(diagnosticTime(lastErrorTime)).append('\n')
                    .append(lastError).append("\n\n");
            count++;
        }

        if (!errorsOnly) {
            int maximum = Math.min(sessions.size(), 50);
            for (int index = 0; index < maximum; index++) {
                CaptureSession session = sessions.get(index);
                report.append("记录 · ")
                        .append(DATE_TIME.format(new Date(session.capturedAt)))
                        .append(" · ").append(OpenWithScenario.labelFor(session.group))
                        .append(" · 候选 ").append(session.candidates.size()).append(" 个\n")
                        .append(valueOr(session.sourceActivity, session.sourcePackage)).append('\n')
                        .append(valueOr(session.action, "无 action"));
                if (!session.mimeType.isEmpty()) {
                    report.append(" · ").append(session.mimeType);
                }
                report.append("\n\n");
                count++;
            }
            report.append("组件操作摘要：\n")
                    .append(ComponentController.operationLog(this)).append('\n');
            count++;
        } else {
            String operationLog = ComponentController.operationLog(this);
            if (operationLog.contains("失败")) {
                report.append("组件控制错误：\n").append(operationLog).append('\n');
                count++;
            }
            for (CaptureSession session : sessions) {
                if (!session.diagnostic.isEmpty()) {
                    report.append("捕获错误 · ")
                            .append(DATE_TIME.format(new Date(session.capturedAt))).append('\n')
                            .append(session.diagnostic).append("\n\n");
                    count++;
                }
            }
        }
        if (count == 0) {
            report.append(errorsOnly ? "当前没有发现错误。" : "当前没有可用日志。");
        }
        return report.toString().trim();
    }

    private void confirmClearComponentLog() {
        new AlertDialog.Builder(this)
                .setTitle("清空组件操作日志？")
                .setMessage("只删除关闭和恢复命令的日志，不会恢复已关闭的 Activity。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空", (dialog, which) -> {
                    ComponentController.clearOperationLog(this);
                    Toast.makeText(this, "组件操作日志已清空", Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    private void chooseMaximumRows() {
        int[] values = {50, 100, 200, 500};
        String[] labels = {"50 条", "100 条", "200 条", "500 条"};
        int current = settings.getInt(CaptureProvider.KEY_MAXIMUM_ROWS, 200);
        int selected = 2;
        for (int index = 0; index < values.length; index++) {
            if (values[index] == current) {
                selected = index;
                break;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("历史记录上限")
                .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                    settings.edit().putInt(CaptureProvider.KEY_MAXIMUM_ROWS, values[which]).apply();
                    dialog.dismiss();
                    Toast.makeText(this, "将保留最近 " + values[which] + " 条记录",
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void reloadModuleAndTest() {
        new AlertDialog.Builder(this)
                .setTitle("刷新模块？")
                .setMessage("将停止系统选择器和安装器进程。不会重启手机，当前未完成的安装或打开操作会被关闭。")
                .setNegativeButton("取消", null)
                .setPositiveButton("继续", (dialog, which) -> {
                    Toast.makeText(this, "正在刷新选择器进程", Toast.LENGTH_SHORT).show();
                    new Thread(() -> {
                        ModuleReloader.Result result = ModuleReloader.reload(this);
                        runOnUiThread(() -> {
                            AlertDialog.Builder builder = new AlertDialog.Builder(this)
                                    .setTitle(result.success ? "刷新完成" : "刷新未完全成功")
                                    .setMessage(result.detail)
                                    .setNegativeButton("关闭", null);
                            if (result.success) {
                                builder.setPositiveButton("安装页测试", (resultDialog, selected) ->
                                        startSelfTest(OpenWithScenario.INSTALL));
                            } else {
                                builder.setPositiveButton("复制结果", (resultDialog, selected) ->
                                        copyText("模块重载结果", result.detail));
                            }
                            builder.show();
                        });
                    }, "OpenWithMonitor-module-reload").start();
                })
                .show();
    }

    private void showSelfTestMenu() {
        List<OpenWithScenario> scenarios = OpenWithScenario.values();
        String[] labels = new String[scenarios.size()];
        for (int index = 0; index < scenarios.size(); index++) {
            OpenWithScenario scenario = scenarios.get(index);
            labels[index] = scenario.label + (scenario.mode == OpenWithScenario.MODE_SHARE
                    ? " · 分享页" : " · 打开页");
        }
        new AlertDialog.Builder(this)
                .setTitle("选择打开页类型")
                .setItems(labels, (dialog, which) -> startSelfTest(scenarios.get(which)))
                .setNegativeButton("取消", null)
                .show();
    }

    private void startSelfTest(OpenWithScenario scenario) {
        CaptureProvider.resetDiagnostics(this);
        String kind = scenario.label + (scenario.mode == OpenWithScenario.MODE_SHARE
                ? "分享页测试" : "打开页测试");
        selectedGroup = scenario.id;
        settings.edit()
                .putLong(KEY_SELF_TEST_STARTED_AT, System.currentTimeMillis())
                .putString(KEY_SELF_TEST_KIND, kind)
                .apply();
        try {
            Intent target;
            if (scenario.mode == OpenWithScenario.MODE_VIEW_FILE) {
                Uri fileUri = DiagnosticApkProvider.prepare(this, scenario);
                target = new Intent(Intent.ACTION_VIEW)
                        .setDataAndType(fileUri, scenario.mimeType)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                target.setClipData(ClipData.newRawUri("诊断文件", fileUri));
            } else if (scenario.mode == OpenWithScenario.MODE_VIEW_WEB) {
                target = new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://example.com/openwithmonitor-self-test"))
                        .addCategory(Intent.CATEGORY_BROWSABLE);
            } else {
                target = new Intent(Intent.ACTION_SEND)
                        .setType(scenario.mimeType)
                        .putExtra(Intent.EXTRA_TEXT, "打开方式管理测试");
            }
            target.putExtra(OpenWithScenario.EXTRA_SCENARIO, scenario.id);
            Intent chooser = Intent.createChooser(target, kind);
            if (scenario.mode == OpenWithScenario.MODE_VIEW_FILE) {
                chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            }
            Toast.makeText(this, "选择器出现后请按返回键", Toast.LENGTH_LONG).show();
            startActivityForResult(chooser, REQUEST_SELF_TEST);
        } catch (Exception error) {
            settings.edit().remove(KEY_SELF_TEST_STARTED_AT).apply();
            new AlertDialog.Builder(this)
                    .setTitle("无法启动系统选择器")
                    .setMessage(error.getClass().getName() + ": " + error.getMessage())
                    .setPositiveButton("知道了", null)
                    .show();
        }
    }

    private void finishPendingSelfTest() {
        if (settings.getLong(KEY_SELF_TEST_STARTED_AT, 0L) <= 0L) {
            return;
        }
        String kind = settings.getString(KEY_SELF_TEST_KIND, "打开页测试");
        settings.edit().remove(KEY_SELF_TEST_STARTED_AT).apply();
        reloadHistory();
        Toast.makeText(this, kind + "已完成，结果已加入记录",
                Toast.LENGTH_LONG).show();
    }

    private void collectRootLogsAndShow(boolean selfTest) {
        if (diagnosticCollectionRunning) {
            return;
        }
        diagnosticCollectionRunning = true;
        Toast.makeText(this, "正在读取并筛选日志", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String rootLogs = readRootLogs();
            runOnUiThread(() -> {
                diagnosticCollectionRunning = false;
                reloadHistory();
                String report = buildDiagnosticsReport()
                        + (selfTest ? "\n\n自检场景："
                        + settings.getString(KEY_SELF_TEST_KIND, "未知") : "")
                        + "\n\n诊断事件时间线：\n" + buildDiagnosticTimeline()
                        + "\n\nRoot / LSPosed 日志：\n" + rootLogs;
                new AlertDialog.Builder(this)
                        .setTitle(selfTest ? "一键自检结果" : "Root 日志诊断")
                        .setMessage(report)
                        .setNegativeButton("关闭", null)
                        .setNeutralButton("导出 TXT", (dialog, which) ->
                                beginDiagnosticExport(report))
                        .setPositiveButton("复制完整报告", (dialog, which) ->
                                copyText("打开方式管理完整诊断", report))
                        .show();
            });
        }, "OpenWithMonitor-root-log").start();
    }

    private String readRootLogs() {
        String command = "logcat -d -v threadtime -t 4000 2>&1; "
                + "for f in /data/adb/lspd/log/*.log /data/adb/lspd/log.old/*.log; do "
                + "[ -f \"$f\" ] && echo \"LSPOSED_FILE:$f\" && tail -n 800 \"$f\"; "
                + "done 2>&1";
        Process process = null;
        try {
            process = new ProcessBuilder("su", "-c", command)
                    .redirectErrorStream(true)
                    .start();
            Process running = process;
            StringBuffer raw = new StringBuffer();
            Thread reader = new Thread(() -> {
                try (BufferedReader stream = new BufferedReader(
                        new InputStreamReader(running.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = stream.readLine()) != null) {
                        raw.append(line).append('\n');
                    }
                } catch (Exception error) {
                    raw.append("读取日志流失败：").append(error).append('\n');
                }
            }, "OpenWithMonitor-root-reader");
            reader.start();
            boolean finished = process.waitFor(20, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
            }
            reader.join(3000L);
            String filtered = filterRootLogs(raw.toString());
            if (!finished) {
                return "Root 命令超时；请确认 Magisk 已授予本应用 Root 权限。\n" + filtered;
            }
            return "Root 命令退出码：" + process.exitValue() + "\n" + filtered;
        } catch (Exception error) {
            if (process != null) {
                process.destroyForcibly();
            }
            return "Root 日志读取失败：" + error.getClass().getName()
                    + ": " + valueOr(error.getMessage(), "无详细信息");
        }
    }

    private static String filterRootLogs(String raw) {
        String[] lines = raw.split("\\R");
        ArrayList<String> matches = new ArrayList<>();
        int followingContext = 0;
        for (String line : lines) {
            String lower = line.toLowerCase(Locale.ROOT);
            boolean relevant = lower.contains("openwithmonitor")
                    || lower.contains("io.github.openwithmonitor")
                    || lower.contains("com.android.intentresolver")
                    || lower.contains("xposed_init")
                    || lower.contains("cannot load module");
            if (relevant) {
                followingContext = 8;
            }
            if (relevant || followingContext > 0) {
                matches.add(line);
                if (!relevant) {
                    followingContext--;
                }
            }
        }
        if (matches.isEmpty()) {
            return "未找到 OpenWithMonitor、LSPosed、Xposed 或 intentresolver 相关日志。";
        }
        int start = Math.max(0, matches.size() - 400);
        StringBuilder output = new StringBuilder();
        if (start > 0) {
            output.append("（仅保留最后 400 行相关日志）\n");
        }
        for (int index = start; index < matches.size(); index++) {
            output.append(matches.get(index)).append('\n');
        }
        return output.toString().trim();
    }

    private String buildDiagnosticTimeline() {
        String json = settings.getString(CaptureProvider.KEY_DIAGNOSTIC_EVENTS, "[]");
        try {
            JSONArray events = new JSONArray(json);
            if (events.length() == 0) {
                return "本次诊断未收到任何事件。";
            }
            StringBuilder output = new StringBuilder();
            for (int index = 0; index < events.length(); index++) {
                JSONObject event = events.getJSONObject(index);
                output.append(index + 1).append(". ")
                        .append(diagnosticTime(event.optLong("time")))
                        .append(" · ").append(event.optString("type", "unknown"));
                appendTimelineValue(output, "阶段", event.optString("phase"));
                appendTimelineValue(output, "包", event.optString("package"));
                appendTimelineValue(output, "进程", event.optString("process"));
                appendTimelineValue(output, "Activity", event.optString("activity"));
                if (event.optInt("count") > 0) {
                    output.append(" · 候选=").append(event.optInt("count"));
                }
                appendTimelineValue(output, "错误", event.optString("error"));
                output.append('\n');
            }
            return output.toString().trim();
        } catch (Exception error) {
            return "事件时间线解析失败：" + error;
        }
    }

    private static void appendTimelineValue(
            StringBuilder output, String label, String value) {
        if (value != null && !value.isEmpty()) {
            output.append(" · ").append(label).append('=').append(value);
        }
    }

    private String buildDiagnosticsReport() {
        long lastPing = settings.getLong(CaptureProvider.KEY_LAST_PING, 0L);
        long lastCapture = settings.getLong(CaptureProvider.KEY_LAST_CAPTURE, 0L);
        long lastErrorTime = settings.getLong(CaptureProvider.KEY_LAST_ERROR_TIME, 0L);
        int hookEvents = settings.getInt(CaptureProvider.KEY_HOOK_EVENTS, 0);
        int entryEvents = settings.getInt(CaptureProvider.KEY_ENTRY_EVENTS, 0);
        int activityEvents = settings.getInt(CaptureProvider.KEY_ACTIVITY_EVENTS, 0);
        long lastEntry = settings.getLong(CaptureProvider.KEY_LAST_ENTRY, 0L);
        int captureCount = settings.getInt(CaptureProvider.KEY_LAST_CAPTURE_COUNT, 0);
        String entryPackage = settings.getString(CaptureProvider.KEY_LAST_ENTRY_PACKAGE, "");
        String entryProcess = settings.getString(CaptureProvider.KEY_LAST_ENTRY_PROCESS, "");
        String hookPackage = settings.getString(CaptureProvider.KEY_LAST_PING_PACKAGE, "");
        String hookActivity = settings.getString(CaptureProvider.KEY_LAST_PING_ACTIVITY, "");
        String hookProcess = settings.getString(CaptureProvider.KEY_LAST_PING_PROCESS, "");
        String hookPhase = settings.getString(CaptureProvider.KEY_LAST_PING_PHASE, "");
        String lastError = settings.getString(CaptureProvider.KEY_LAST_ERROR, "");

        String conclusion;
        if (lastCapture > 0L) {
            conclusion = "Hook 与保存链路已工作。";
        } else if (activityEvents > 0) {
            conclusion = "已命中选择器 Activity，但候选捕获尚未成功。";
        } else if (entryEvents <= 0) {
            conclusion = "未收到模块入口回报：LSPosed 没有注入选择器进程，或入口回报被系统拦截。";
        } else {
            conclusion = "模块已进入选择器进程，但尚未命中选择器 Activity 生命周期。";
        }

        return "打开方式管理诊断\n"
                + "模块版本：" + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")\n"
                + "设备：" + Build.MANUFACTURER + " " + Build.MODEL
                + " / Android " + Build.VERSION.RELEASE + " / API " + Build.VERSION.SDK_INT + "\n"
                + "判断：" + conclusion + "\n\n"
                + "模块入口回调次数：" + entryEvents + "\n"
                + "最后模块入口：" + diagnosticTime(lastEntry) + "\n"
                + "入口包：" + valueOr(entryPackage, "无") + "\n"
                + "入口进程：" + valueOr(entryProcess, "无") + "\n\n"
                + "Activity 回调次数：" + activityEvents + "\n"
                + "诊断回调总数：" + hookEvents + "\n"
                + "最后回调：" + diagnosticTime(lastPing) + "\n"
                + "最后阶段：" + valueOr(hookPhase, "无") + "\n"
                + "Hook 包：" + valueOr(hookPackage, "无") + "\n"
                + "Hook 进程：" + valueOr(hookProcess, "无") + "\n"
                + "Hook Activity：" + valueOr(hookActivity, "无") + "\n\n"
                + "最后捕获：" + diagnosticTime(lastCapture) + "\n"
                + "最后候选数量：" + captureCount + "\n"
                + "最后错误时间：" + diagnosticTime(lastErrorTime) + "\n"
                + "最后错误：" + valueOr(lastError, "无") + "\n\n"
                + resolveChooserReport() + "\n"
                + "\n组件控制日志：\n" + ComponentController.operationLog(this) + "\n\n"
                + "说明：普通应用无法直接读取 LSPosed 的作用域配置，以上状态通过注入进程回调判断。";
    }

    private String resolveChooserReport() {
        PackageManager packageManager = getPackageManager();
        Intent webTarget = new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
                .addCategory(Intent.CATEGORY_BROWSABLE);
        Intent webChooser = Intent.createChooser(webTarget, "诊断");
        Intent textTarget = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "OpenWithMonitor");
        Intent textChooser = Intent.createChooser(textTarget, "诊断");

        StringBuilder result = new StringBuilder("系统选择器解析：\n");
        appendResolvedActivity(result, "CHOOSER(web)",
                packageManager.resolveActivity(webChooser, PackageManager.MATCH_DEFAULT_ONLY));
        appendResolvedActivity(result, "VIEW(web)",
                packageManager.resolveActivity(webTarget, PackageManager.MATCH_DEFAULT_ONLY));
        appendResolvedActivity(result, "CHOOSER(text)",
                packageManager.resolveActivity(textChooser, PackageManager.MATCH_DEFAULT_ONLY));

        List<ResolveInfo> chooserActivities = packageManager.queryIntentActivities(
                webChooser, PackageManager.MATCH_ALL);
        result.append("CHOOSER 处理器数量：").append(chooserActivities.size()).append('\n');
        int maximum = Math.min(chooserActivities.size(), 12);
        for (int index = 0; index < maximum; index++) {
            ResolveInfo info = chooserActivities.get(index);
            if (info.activityInfo != null) {
                result.append("- ")
                        .append(info.activityInfo.packageName)
                        .append('/')
                        .append(info.activityInfo.name)
                        .append('\n');
            }
        }
        return result.toString();
    }

    private static void appendResolvedActivity(
            StringBuilder output, String label, ResolveInfo info) {
        output.append(label).append("：");
        if (info == null || info.activityInfo == null) {
            output.append("未解析\n");
            return;
        }
        output.append(info.activityInfo.packageName)
                .append('/')
                .append(info.activityInfo.name)
                .append('\n');
    }

    private static String diagnosticTime(long timestamp) {
        return timestamp <= 0L ? "无" : DATE_TIME.format(new Date(timestamp));
    }

    private void renderHistory() {
        if (historyContainer == null || searchInput == null) {
            return;
        }
        historyContainer.removeAllViews();
        String query = searchInput.getText().toString().trim().toLowerCase(Locale.ROOT);
        int visible = 0;
        int matched = 0;
        int groupTotal = 0;
        View focusedView = null;
        for (CaptureSession session : sessions) {
            if (!OpenWithScenario.ALL.equals(selectedGroup)
                    && !selectedGroup.equals(session.group)) {
                continue;
            }
            groupTotal++;
            if (!session.matches(query)) {
                continue;
            }
            matched++;
            if (visible >= historyVisibleLimit && session.id != focusedSessionId) {
                continue;
            }
            View card = createSessionCard(session);
            historyContainer.addView(card);
            visible++;
            if (session.id == focusedSessionId) {
                focusedView = card;
            }
        }
        if (visible < matched) {
            resultCountText.setText("显示 " + visible + " / " + matched + " 条记录");
        } else {
            resultCountText.setText(query.isEmpty()
                    ? OpenWithScenario.labelFor(selectedGroup) + " · " + groupTotal + " 条记录"
                    : "找到 " + matched + " 条记录");
        }
        disabledComponentsButton.setText(disabledComponentCount > 0
                ? "组件恢复 " + disabledComponentCount : "组件恢复");

        if (visible == 0) {
            TextView empty = text(query.isEmpty()
                            ? OpenWithScenario.labelFor(selectedGroup)
                            + "分类还没有记录"
                            : "没有匹配的记录",
                    15, R.color.app_text_secondary, false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(24), dp(72), dp(24), dp(72));
            historyContainer.addView(empty, matchWrap());
        }

        if (visible < matched) {
            int nextCount = Math.min(HISTORY_BATCH_SIZE, matched - visible);
            Button loadMore = compactButton("继续显示 " + nextCount + " 条");
            applyButtonIcon(loadMore, R.drawable.ic_nav_manage,
                    getColor(R.color.app_primary_dark));
            loadMore.setOnClickListener(view -> {
                historyVisibleLimit += HISTORY_BATCH_SIZE;
                renderHistory();
            });
            LinearLayout.LayoutParams moreParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
            moreParams.setMargins(0, dp(2), 0, dp(12));
            historyContainer.addView(loadMore, moreParams);
        }

        if (focusedView != null) {
            View target = focusedView;
            historyScroll.post(() -> historyScroll.smoothScrollTo(0, target.getTop()));
            focusedSessionId = -1L;
        }
    }

    private View createSessionCard(CaptureSession session) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(12));
        card.setBackground(roundedBackground(
                getColor(R.color.app_surface_container), Color.TRANSPARENT, 8));
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.setMargins(0, 0, 0, dp(10));
        card.setLayoutParams(cardParams);

        LinearLayout heading = new LinearLayout(this);
        heading.setOrientation(LinearLayout.HORIZONTAL);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        TextView time = text(DATE_TIME.format(new Date(session.capturedAt)),
                14, R.color.app_text, true);
        heading.addView(time, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView count = text(OpenWithScenario.labelFor(session.group) + " · "
                        + session.candidates.size() + " 个 Activity",
                11, session.candidates.isEmpty() ? R.color.app_warning : R.color.app_primary_dark,
                true);
        count.setPadding(dp(8), dp(4), dp(8), dp(4));
        count.setBackground(roundedBackground(
                getColor(session.candidates.isEmpty()
                        ? R.color.app_accent_soft : R.color.app_primary_soft),
                Color.TRANSPARENT, 12));
        LinearLayout.LayoutParams countParams = wrapWrap();
        countParams.setMarginStart(dp(8));
        heading.addView(count, countParams);
        card.addView(heading, matchWrap());

        String intentSummary = valueOr(session.action, "无 action");
        if (!session.mimeType.isEmpty()) {
            intentSummary += " · " + session.mimeType;
        }
        TextView intent = text(intentSummary, 13, R.color.app_text_secondary, false);
        intent.setPadding(0, dp(5), 0, 0);
        intent.setSingleLine(false);
        card.addView(intent, matchWrap());

        if (!session.data.isEmpty()) {
            TextView data = monospace(session.data, 12, R.color.app_text_secondary);
            data.setPadding(0, dp(4), 0, 0);
            data.setTextIsSelectable(true);
            card.addView(data, matchWrap());
        }

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(0, dp(6), 0, 0);
        Button read = compactButton("阅读");
        applyButtonIcon(read, R.drawable.ic_read, getColor(R.color.app_primary_dark));
        read.setBackground(rippleBackground(
                Color.TRANSPARENT, Color.TRANSPARENT, 8, getColor(R.color.app_primary)));
        read.setOnClickListener(view -> showSessionReport(session));
        actions.addView(read, actionCellParams(false));
        Button export = compactButton("导出");
        applyButtonIcon(export, R.drawable.ic_download, getColor(R.color.app_primary_dark));
        export.setBackground(rippleBackground(
                Color.TRANSPARENT, Color.TRANSPARENT, 8, getColor(R.color.app_primary)));
        export.setOnClickListener(view -> beginSessionExport(session));
        actions.addView(export, actionCellParams(true));
        Button delete = compactIconButton(R.drawable.ic_delete,
                getColor(R.color.app_error), "删除这条记录");
        delete.setOnClickListener(view -> confirmDeleteSession(session));
        LinearLayout.LayoutParams deleteParams = new LinearLayout.LayoutParams(dp(44), dp(44));
        deleteParams.setMarginStart(dp(6));
        actions.addView(delete, deleteParams);
        Button expand = compactButton(expandedSessions.contains(session.id) ? "收起管理" : "管理组件");
        applyButtonIcon(expand, R.drawable.ic_nav_manage, getColor(R.color.app_primary_dark));
        expand.setBackground(rippleBackground(
                getColor(R.color.app_primary_soft), Color.TRANSPARENT, 8,
                getColor(R.color.app_primary)));
        actions.addView(expand, actionCellParams(true));
        card.addView(actions, matchWrap());

        LinearLayout details = new LinearLayout(this);
        details.setOrientation(LinearLayout.VERTICAL);
        boolean initiallyExpanded = expandedSessions.contains(session.id);
        details.setVisibility(initiallyExpanded ? View.VISIBLE : View.GONE);
        card.addView(details, matchWrap());
        boolean[] detailsPopulated = {false};
        if (initiallyExpanded) {
            populateDetails(details, session);
            detailsPopulated[0] = true;
        }

        expand.setOnClickListener(view -> {
            if (expandedSessions.remove(session.id)) {
                details.setVisibility(View.GONE);
                expand.setText("管理组件");
            } else {
                expandedSessions.add(session.id);
                if (!detailsPopulated[0]) {
                    populateDetails(details, session);
                    detailsPopulated[0] = true;
                }
                details.setVisibility(View.VISIBLE);
                expand.setText("收起管理");
            }
        });
        return card;
    }

    private void confirmDeleteSession(CaptureSession session) {
        new AlertDialog.Builder(this)
                .setTitle("删除这条记录？")
                .setMessage(DATE_TIME.format(new Date(session.capturedAt)) + "\n"
                        + OpenWithScenario.labelFor(session.group) + " · "
                        + session.candidates.size() + " 个 Activity\n\n"
                        + "只删除这条监测记录，不会修改任何应用或 Activity 状态。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (dialog, which) -> {
                    boolean deleted = database.delete(session.id);
                    if (deleted) {
                        expandedSessions.remove(session.id);
                        reloadHistory();
                        Toast.makeText(this, "记录已删除", Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(this, "记录不存在或已被删除", Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }

    private void showSessionReport(CaptureSession session) {
        String report = formatSession(session);
        new AlertDialog.Builder(this)
                .setTitle(OpenWithScenario.labelFor(session.group) + "记录详情")
                .setMessage(report)
                .setNegativeButton("关闭", null)
                .setNeutralButton("导出 TXT", (dialog, which) -> beginSessionExport(session))
                .setPositiveButton("复制", (dialog, which) ->
                        copyText("打开方式记录", report))
                .show();
    }

    private void populateDetails(LinearLayout details, CaptureSession session) {
        View divider = new View(this);
        divider.setBackgroundColor(getColor(R.color.app_divider));
        LinearLayout.LayoutParams dividerParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        dividerParams.setMargins(0, dp(6), 0, dp(10));
        details.addView(divider, dividerParams);

        details.addView(detailLine("选择器", valueOr(session.sourceActivity, session.sourcePackage)));
        details.addView(detailLine("解析方式", session.hookStrategy));
        details.addView(detailLine("Intent flags", String.format(Locale.ROOT,
                "0x%08X", session.flags)));
        if (!session.categories.isEmpty()) {
            details.addView(detailLine("Categories", session.categories));
        }
        if (!session.diagnostic.isEmpty()) {
            TextView warning = text(session.diagnostic, 13, R.color.app_warning, false);
            warning.setPadding(0, dp(6), 0, dp(6));
            details.addView(warning, matchWrap());
        }

        for (int index = 0; index < session.candidates.size(); index++) {
            details.addView(createCandidateRow(session.candidates.get(index), index + 1));
        }
    }

    private View createCandidateRow(CandidateActivity candidate, int number) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));
        row.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout.LayoutParams rowLayout = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLayout.setMargins(0, 0, 0, 0);
        row.setLayoutParams(rowLayout);

        View separator = new View(this);
        separator.setBackgroundColor(getColor(R.color.app_divider));
        row.addView(separator, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        LinearLayout identity = new LinearLayout(this);
        identity.setOrientation(LinearLayout.HORIZONTAL);
        identity.setGravity(Gravity.CENTER_VERTICAL);
        identity.setPadding(0, dp(10), 0, 0);

        ImageView icon = new ImageView(this);
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        Drawable drawable = loadActivityIcon(candidate);
        if (drawable != null) {
            icon.setImageDrawable(drawable);
        } else {
            icon.setImageResource(R.drawable.ic_launcher);
        }
        identity.addView(icon, new LinearLayout.LayoutParams(dp(40), dp(40)));

        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(dp(10), 0, dp(8), 0);
        TextView label = text(number + ". " + valueOr(candidate.label, candidate.packageName),
                14, R.color.app_text, true);
        labels.addView(label, matchWrap());
        TextView packageName = monospace(candidate.packageName, 12, R.color.app_text_secondary);
        packageName.setTextIsSelectable(true);
        labels.addView(packageName, matchWrap());
        TextView activityName = monospace(candidate.activityName, 12, R.color.app_text_secondary);
        activityName.setTextIsSelectable(true);
        labels.addView(activityName, matchWrap());
        String attributes = (candidate.systemApp ? "系统应用" : "用户应用")
                + " · " + (candidate.exported ? "已导出" : "未导出")
                + " · " + valueOr(candidate.source, "未知来源");
        TextView meta = text(attributes, 11, R.color.app_text_secondary, false);
        labels.addView(meta, matchWrap());
        identity.addView(labels, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(identity, matchWrap());

        LinearLayout candidateActions = new LinearLayout(this);
        candidateActions.setOrientation(LinearLayout.HORIZONTAL);
        candidateActions.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        candidateActions.setPadding(0, dp(8), 0, 0);

        boolean enabledNow = !ComponentController.isDisabled(this, candidate);
        Switch enabledSwitch = new Switch(this);
        enabledSwitch.setTextSize(12);
        enabledSwitch.setTextColor(getColor(enabledNow
                ? R.color.app_primary_dark : R.color.app_warning));
        setComponentSwitchState(enabledSwitch, enabledNow);
        enabledSwitch.setContentDescription("启用或关闭 " + candidate.componentName());
        enabledSwitch.setOnCheckedChangeListener((button, desiredEnabled) -> {
            if (Boolean.TRUE.equals(button.getTag())) {
                return;
            }
            boolean currentEnabled = !ComponentController.isDisabled(this, candidate);
            setComponentSwitchState((Switch) button, currentEnabled);
            if (desiredEnabled != currentEnabled) {
                confirmComponentStateChange(candidate, desiredEnabled, (Switch) button);
            }
        });
        candidateActions.addView(enabledSwitch, new LinearLayout.LayoutParams(
                0, dp(44), 1f));

        Button copy = compactButton("复制");
        applyButtonIcon(copy, R.drawable.ic_read, getColor(R.color.app_primary_dark));
        copy.setContentDescription("复制包名和 Activity");
        copy.setTooltipText("复制包名和 Activity 完整类名");
        copy.setOnClickListener(view -> copyText("Activity 组件", candidate.componentName()));
        LinearLayout.LayoutParams copyParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        copyParams.setMarginStart(dp(8));
        candidateActions.addView(copy, copyParams);
        row.addView(candidateActions, matchWrap());
        return row;
    }

    private void setComponentSwitchState(Switch toggle, boolean enabled) {
        toggle.setTag(Boolean.TRUE);
        toggle.setChecked(enabled);
        toggle.setText(enabled ? "已启用" : "已关闭");
        toggle.setTextColor(getColor(enabled ? R.color.app_primary_dark : R.color.app_warning));
        toggle.setTag(null);
    }

    private void confirmComponentStateChange(
            CandidateActivity candidate, boolean desiredEnabled, Switch toggle) {
        if (!desiredEnabled && ComponentController.isProtectedResolver(candidate)) {
            new AlertDialog.Builder(this)
                    .setTitle("不能关闭此组件")
                    .setMessage("该组件负责显示系统选择器或本模块界面，关闭后将无法继续监测和恢复。\n\n"
                            + candidate.componentName())
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }

        String warning = "组件：\n" + candidate.componentName();
        if (!desiredEnabled) {
            warning += "\n\n关闭后，该 Activity 将不会再出现在系统解析结果中。";
            if (candidate.systemApp) {
                warning += "\n\n这是系统应用组件，误关可能导致安装或打开文件功能异常。";
            }
        } else {
            warning += "\n\n恢复后，该 Activity 可以重新参与系统 Intent 解析。";
        }
        new AlertDialog.Builder(this)
                .setTitle(desiredEnabled ? "恢复 Activity？" : "关闭 Activity？")
                .setMessage(warning)
                .setNegativeButton("取消", null)
                .setPositiveButton(desiredEnabled ? "恢复" : "关闭", (dialog, which) ->
                        executeComponentStateChange(candidate, desiredEnabled, toggle))
                .show();
    }

    private void executeComponentStateChange(
            CandidateActivity candidate, boolean desiredEnabled, Switch toggle) {
        toggle.setEnabled(false);
        Toast.makeText(this, "正在请求 Root 执行", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            ComponentController.Result result = ComponentController.setEnabled(
                    this, candidate, desiredEnabled);
            runOnUiThread(() -> {
                boolean actualEnabled = !ComponentController.isDisabled(this, candidate);
                if (result.success) {
                    if (desiredEnabled) {
                        ComponentController.forgetDisabled(this, candidate);
                    } else {
                        ComponentController.rememberDisabled(this, candidate);
                    }
                    reloadHistory();
                    Toast.makeText(this,
                            desiredEnabled ? "Activity 已恢复" : "Activity 已关闭",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                toggle.setEnabled(true);
                setComponentSwitchState(toggle, actualEnabled);
                new AlertDialog.Builder(this)
                        .setTitle(desiredEnabled ? "恢复失败" : "关闭失败")
                        .setMessage(result.detail + "\n\n当前状态："
                                + (actualEnabled ? "已启用" : "已关闭"))
                        .setPositiveButton("知道了", null)
                        .show();
            });
        }, "OpenWithMonitor-component-control").start();
    }

    private void showDisabledComponents() {
        ArrayList<CandidateActivity> components = new ArrayList<>(
                ComponentController.rememberedDisabled(this));
        if (components.isEmpty()) {
            Toast.makeText(this, "没有由本应用关闭的组件", Toast.LENGTH_SHORT).show();
            return;
        }
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(12), dp(4), dp(12), dp(12));

        EditText recoverySearch = new EditText(this);
        recoverySearch.setSingleLine(true);
        recoverySearch.setHint("搜索应用名、包名或 Activity");
        recoverySearch.setTextSize(14);
        recoverySearch.setTextColor(getColor(R.color.app_text));
        recoverySearch.setHintTextColor(getColor(R.color.app_text_secondary));
        recoverySearch.setBackground(roundedBackground(
                getColor(R.color.app_surface_container_high), Color.TRANSPARENT, 24));
        Drawable searchIcon = getDrawable(R.drawable.ic_search).mutate();
        searchIcon.setTint(getColor(R.color.app_text_secondary));
        recoverySearch.setCompoundDrawablesWithIntrinsicBounds(searchIcon, null, null, null);
        recoverySearch.setCompoundDrawablePadding(dp(8));
        recoverySearch.setPadding(dp(14), 0, dp(14), 0);
        content.addView(recoverySearch, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50)));

        TextView resultSummary = text("", 12, R.color.app_text_secondary, false);
        LinearLayout.LayoutParams summaryParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        summaryParams.setMargins(dp(4), dp(10), dp(4), dp(6));
        content.addView(resultSummary, summaryParams);

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(list, matchWrap());
        content.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        AlertDialog[] dialogHolder = new AlertDialog[1];
        Runnable[] renderResults = new Runnable[1];
        Runnable[] refreshResults = new Runnable[1];
        int[] visibleLimit = {RECOVERY_BATCH_SIZE};
        renderResults[0] = () -> {
            if (components.isEmpty()) {
                if (dialogHolder[0] != null) {
                    dialogHolder[0].dismiss();
                }
                return;
            }
            String query = recoverySearch.getText().toString().trim().toLowerCase(Locale.ROOT);
            list.removeAllViews();
            int visible = 0;
            int matched = 0;
            for (CandidateActivity candidate : components) {
                if (!matchesRecoveryQuery(candidate, query)) {
                    continue;
                }
                matched++;
                if (visible >= visibleLimit[0]) {
                    continue;
                }
                list.addView(createRecoveryRow(candidate, refreshResults[0]));
                visible++;
            }
            resultSummary.setText(query.isEmpty()
                    ? "显示 " + visible + " / " + components.size() + " 个已关闭组件"
                    : "匹配 " + matched + " 个，显示 " + visible + " 个");
            if (matched == 0) {
                TextView empty = text("没有匹配的已关闭组件", 14,
                        R.color.app_text_secondary, false);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(dp(20), dp(52), dp(20), dp(52));
                list.addView(empty, matchWrap());
            }
            if (visible < matched) {
                int nextCount = Math.min(RECOVERY_BATCH_SIZE, matched - visible);
                Button loadMore = compactButton("继续显示 " + nextCount + " 个");
                loadMore.setOnClickListener(view -> {
                    visibleLimit[0] += RECOVERY_BATCH_SIZE;
                    renderResults[0].run();
                });
                list.addView(loadMore, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
            }
        };
        refreshResults[0] = () -> {
            components.clear();
            components.addAll(ComponentController.rememberedDisabled(this));
            disabledComponentCount = components.size();
            disabledComponentsButton.setText(disabledComponentCount > 0
                    ? "组件恢复 " + disabledComponentCount : "组件恢复");
            renderResults[0].run();
        };
        recoverySearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                visibleLimit[0] = RECOVERY_BATCH_SIZE;
                uiHandler.removeCallbacks(renderResults[0]);
                uiHandler.postDelayed(renderResults[0], SEARCH_RENDER_DELAY_MS);
            }
            @Override public void afterTextChanged(Editable s) { }
        });
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("组件恢复")
                .setView(content)
                .setNegativeButton("关闭", null)
                .create();
        dialogHolder[0] = dialog;
        renderResults[0].run();
        dialog.setOnDismissListener(ignored -> uiHandler.removeCallbacks(renderResults[0]));
        dialog.show();
    }

    private boolean matchesRecoveryQuery(CandidateActivity candidate, String query) {
        if (query.isEmpty()) {
            return true;
        }
        return candidate.label.toLowerCase(Locale.ROOT).contains(query)
                || candidate.packageName.toLowerCase(Locale.ROOT).contains(query)
                || candidate.activityName.toLowerCase(Locale.ROOT).contains(query)
                || candidate.componentName().toLowerCase(Locale.ROOT).contains(query);
    }

    private View createRecoveryRow(CandidateActivity candidate, Runnable refreshResults) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(12), dp(10), dp(12));
        row.setBackground(roundedBackground(
                getColor(R.color.app_surface_container), Color.TRANSPARENT, 8));
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowParams.setMargins(0, 0, 0, dp(8));
        row.setLayoutParams(rowParams);

        ImageView icon = new ImageView(this);
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        Drawable drawable = loadActivityIcon(candidate);
        icon.setImageDrawable(drawable == null ? getDrawable(R.drawable.ic_launcher) : drawable);
        row.addView(icon, new LinearLayout.LayoutParams(dp(40), dp(40)));

        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(dp(10), 0, dp(8), 0);
        labels.addView(text(valueOr(candidate.label, candidate.packageName),
                14, R.color.app_text, true), matchWrap());
        TextView component = monospace(candidate.componentName(), 11, R.color.app_text_secondary);
        component.setTextIsSelectable(true);
        labels.addView(component, matchWrap());
        boolean disabled = ComponentController.isDisabled(this, candidate);
        TextView state = text(disabled ? "已关闭" : "已在外部恢复",
                11, disabled ? R.color.app_accent : R.color.app_primary_dark, true);
        state.setPadding(dp(6), dp(2), dp(6), dp(2));
        state.setBackground(roundedBackground(
                getColor(disabled ? R.color.app_accent_soft : R.color.app_primary_soft),
                getColor(disabled ? R.color.app_accent : R.color.app_primary), 8));
        LinearLayout.LayoutParams stateParams = wrapWrap();
        stateParams.setMargins(0, dp(5), 0, 0);
        labels.addView(state, stateParams);
        row.addView(labels, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button action = compactButton(disabled ? "恢复启用" : "移除记录");
        applyButtonIcon(action,
                disabled ? R.drawable.ic_nav_settings : R.drawable.ic_delete,
                getColor(disabled ? R.color.app_primary_dark : R.color.app_error));
        if (!disabled) {
            action.setTextColor(getColor(R.color.app_error));
            action.setBackground(rippleBackground(
                    getColor(R.color.app_error_soft), Color.TRANSPARENT, 22,
                    getColor(R.color.app_error)));
        }
        action.setOnClickListener(view -> {
            if (!ComponentController.isDisabled(this, candidate)) {
                ComponentController.forgetDisabled(this, candidate);
                reloadHistory();
                refreshResults.run();
                Toast.makeText(this, "恢复记录已移除", Toast.LENGTH_SHORT).show();
                return;
            }
            new AlertDialog.Builder(this)
                    .setTitle("恢复 Activity？")
                    .setMessage(candidate.componentName()
                            + "\n\n恢复后，该 Activity 会重新参与系统打开方式匹配。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("恢复启用", (confirmDialog, which) ->
                            restoreFromRecoveryList(candidate, action, refreshResults))
                    .show();
        });
        row.addView(action, wrap48());
        return row;
    }

    private void restoreFromRecoveryList(
            CandidateActivity candidate,
            Button action,
            Runnable refreshResults) {
        action.setEnabled(false);
        action.setText("恢复中");
        new Thread(() -> {
            ComponentController.Result result = ComponentController.setEnabled(this, candidate, true);
            runOnUiThread(() -> {
                if (result.success) {
                    ComponentController.forgetDisabled(this, candidate);
                    reloadHistory();
                    refreshResults.run();
                    Toast.makeText(this, "Activity 已恢复启用", Toast.LENGTH_SHORT).show();
                    return;
                }
                action.setEnabled(true);
                action.setText("重试恢复");
                new AlertDialog.Builder(this)
                        .setTitle("恢复失败")
                        .setMessage(result.detail)
                        .setPositiveButton("知道了", null)
                        .show();
            });
        }, "OpenWithMonitor-component-restore").start();
    }

    private Drawable loadActivityIcon(CandidateActivity candidate) {
        Drawable.ConstantState cached = activityIconCache.get(candidate.componentName());
        if (cached != null) {
            return cached.newDrawable(getResources()).mutate();
        }
        Drawable drawable = null;
        try {
            drawable = getPackageManager().getActivityIcon(
                    new ComponentName(candidate.packageName, candidate.activityName));
        } catch (Exception ignored) {
            try {
                drawable = getPackageManager().getApplicationIcon(candidate.packageName);
            } catch (Exception ignoredAgain) {
            }
        }
        if (drawable != null && drawable.getConstantState() != null) {
            activityIconCache.put(candidate.componentName(), drawable.getConstantState());
        }
        return drawable;
    }

    private TextView detailLine(String label, String value) {
        TextView text = text(label + "：" + valueOr(value, "无"),
                12, R.color.app_text_secondary, false);
        text.setPadding(0, dp(2), 0, dp(2));
        text.setTextIsSelectable(true);
        return text;
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    REQUEST_NOTIFICATIONS);
        }
    }

    private void confirmClear() {
        List<CaptureSession> targetSessions = selectedSessions();
        if (targetSessions.isEmpty()) {
            Toast.makeText(this, "没有可清空的记录", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean clearAll = OpenWithScenario.ALL.equals(selectedGroup);
        String category = OpenWithScenario.labelFor(selectedGroup);
        new AlertDialog.Builder(this)
                .setTitle(clearAll ? "清空全部记录？" : "清空" + category + "记录？")
                .setMessage("将删除" + (clearAll ? "全部" : category + "分类的")
                        + targetSessions.size() + " 条监测记录，不会修改任何应用或 Activity。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空", (dialog, which) -> {
                    if (clearAll) {
                        database.clear();
                    } else {
                        database.clearGroup(selectedGroup);
                    }
                    reloadHistory();
                    Toast.makeText(this, clearAll ? "全部记录已清空" : category + "记录已清空",
                            Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    private void beginExport() {
        List<CaptureSession> targetSessions = selectedSessions();
        if (targetSessions.isEmpty()) {
            Toast.makeText(this, "没有可导出的记录", Toast.LENGTH_SHORT).show();
            return;
        }
        String category = OpenWithScenario.labelFor(selectedGroup);
        StringBuilder export = new StringBuilder("打开方式管理导出\n")
                .append("分类：").append(category).append("\n")
                .append("记录数：").append(targetSessions.size()).append("\n\n");
        for (CaptureSession session : targetSessions) {
            export.append(formatSession(session)).append("\n\n");
        }
        pendingExportText = export.toString();
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TITLE,
                        "打开方式管理-" + category + "-"
                                + FILE_TIME.format(new Date()) + ".txt");
        startActivityForResult(intent, REQUEST_EXPORT);
    }

    private void beginSessionExport(CaptureSession session) {
        pendingExportText = "打开方式管理记录\n\n" + formatSession(session) + "\n";
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TITLE,
                        "打开方式管理-" + OpenWithScenario.labelFor(session.group) + "-"
                                + FILE_TIME.format(new Date(session.capturedAt)) + ".txt");
        startActivityForResult(intent, REQUEST_EXPORT);
    }

    private List<CaptureSession> selectedSessions() {
        ArrayList<CaptureSession> result = new ArrayList<>();
        for (CaptureSession session : sessions) {
            if (OpenWithScenario.ALL.equals(selectedGroup)
                    || selectedGroup.equals(session.group)) {
                result.add(session);
            }
        }
        return result;
    }

    private void beginDiagnosticExport(String report) {
        pendingExportText = report;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TITLE,
                        "打开方式管理-完整诊断-" + FILE_TIME.format(new Date()) + ".txt");
        startActivityForResult(intent, REQUEST_EXPORT);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_SELF_TEST) {
            finishPendingSelfTest();
            return;
        }
        if (requestCode != REQUEST_EXPORT || resultCode != RESULT_OK
                || data == null || data.getData() == null || pendingExportText == null) {
            return;
        }
        Uri destination = data.getData();
        try (OutputStream stream = getContentResolver().openOutputStream(destination, "w")) {
            if (stream == null) {
                throw new IllegalStateException("无法打开导出文件");
            }
            stream.write(pendingExportText.getBytes(StandardCharsets.UTF_8));
            Toast.makeText(this, "导出完成", Toast.LENGTH_SHORT).show();
        } catch (Exception error) {
            new AlertDialog.Builder(this)
                    .setTitle("导出失败")
                    .setMessage(error.getMessage())
                    .setPositiveButton("知道了", null)
                    .show();
        } finally {
            pendingExportText = null;
        }
    }

    private String formatSession(CaptureSession session) {
        StringBuilder text = new StringBuilder();
        text.append("时间：").append(DATE_TIME.format(new Date(session.capturedAt))).append('\n');
        text.append("分类：").append(OpenWithScenario.labelFor(session.group)).append('\n');
        text.append("选择器：").append(valueOr(session.sourceActivity, session.sourcePackage)).append('\n');
        text.append("Action：").append(valueOr(session.action, "无")).append('\n');
        text.append("URI：").append(valueOr(session.data, "无")).append('\n');
        text.append("MIME：").append(valueOr(session.mimeType, "无")).append('\n');
        text.append("Categories：").append(valueOr(session.categories, "无")).append('\n');
        text.append("Flags：").append(String.format(Locale.ROOT, "0x%08X", session.flags)).append('\n');
        text.append("解析方式：").append(valueOr(session.hookStrategy, "未知")).append('\n');
        text.append("候选 Activity：").append(session.candidates.size()).append(" 个\n");
        for (int index = 0; index < session.candidates.size(); index++) {
            CandidateActivity candidate = session.candidates.get(index);
            text.append(index + 1).append(". ").append(candidate.label).append('\n');
            text.append("   ").append(candidate.componentName()).append('\n');
        }
        if (!session.diagnostic.isEmpty()) {
            text.append("诊断：").append(session.diagnostic).append('\n');
        }
        return text.toString().trim();
    }

    private void copyText(String label, String value) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText(label, value));
        Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show();
    }

    private TextView text(String value, int sizeSp, int colorResource, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sizeSp);
        view.setTextColor(getColor(colorResource));
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setLetterSpacing(0f);
        if (bold) {
            view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }
        return view;
    }

    private TextView monospace(String value, int sizeSp, int colorResource) {
        TextView view = text(value, sizeSp, colorResource, false);
        view.setTypeface(Typeface.MONOSPACE);
        return view;
    }

    private ImageView iconView(int drawableRes, int tintColor, int sizeDp) {
        ImageView view = new ImageView(this);
        Drawable icon = getDrawable(drawableRes).mutate();
        icon.setTint(tintColor);
        view.setImageDrawable(icon);
        view.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        view.setMinimumWidth(dp(sizeDp));
        view.setMinimumHeight(dp(sizeDp));
        return view;
    }

    private Button compactButton(String label) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(12);
        button.setTextColor(getColor(R.color.app_primary_dark));
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setAllCaps(false);
        button.setLetterSpacing(0f);
        button.setGravity(Gravity.CENTER);
        button.setElevation(0f);
        button.setStateListAnimator(null);
        button.setPadding(dp(10), 0, dp(10), 0);
        button.setBackground(rippleBackground(
                getColor(R.color.app_primary_soft), Color.TRANSPARENT, 24,
                getColor(R.color.app_primary)));
        return button;
    }

    private Button compactIconButton(int drawableRes, int tintColor, String description) {
        Button button = compactButton("");
        applyButtonIcon(button, drawableRes, tintColor);
        button.setCompoundDrawablePadding(0);
        button.setPadding(dp(10), 0, dp(10), 0);
        button.setContentDescription(description);
        button.setTooltipText(description);
        button.setBackground(rippleBackground(
                Color.TRANSPARENT, Color.TRANSPARENT, 22, getColor(R.color.app_primary)));
        return button;
    }

    private void applyButtonIcon(Button button, int drawableRes, int tintColor) {
        Drawable icon = getDrawable(drawableRes).mutate();
        icon.setTint(tintColor);
        icon.setBounds(0, 0, dp(18), dp(18));
        button.setCompoundDrawables(icon, null, null, null);
        button.setCompoundDrawablePadding(dp(6));
    }

    private RippleDrawable rippleBackground(
            int fillColor, int strokeColor, int radiusDp, int rippleColor) {
        GradientDrawable content = roundedBackground(fillColor, strokeColor, radiusDp);
        int pressedColor = Color.argb(42, Color.red(rippleColor),
                Color.green(rippleColor), Color.blue(rippleColor));
        return new RippleDrawable(ColorStateList.valueOf(pressedColor), content, null);
    }

    private GradientDrawable roundedBackground(int fillColor, int strokeColor, int radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fillColor);
        drawable.setCornerRadius(dp(radiusDp));
        drawable.setStroke(dp(1), strokeColor);
        return drawable;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams wrapWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams wrap48() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48));
    }

    private LinearLayout.LayoutParams actionCellParams(boolean withStartMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(44), 1f);
        if (withStartMargin) {
            params.setMarginStart(dp(6));
        }
        return params;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static String valueOr(String value, String fallback) {
        return value == null || value.isEmpty() ? fallback : value;
    }
}
