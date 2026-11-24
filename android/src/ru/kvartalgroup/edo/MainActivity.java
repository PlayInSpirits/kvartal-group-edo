package ru.kvartalgroup.edo;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.text.InputFilter;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.io.OutputStream;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

public final class MainActivity extends Activity {
    private static final int BG = 0xfff6f5fc;
    private static final int SURFACE = Color.WHITE;
    private static final int INK = 0xff20183a;
    private static final int MUTED = 0xff625977;
    private static final int ACCENT = 0xff5c37de;
    private static final int LIGHT_ACCENT = 0xffeee9ff;
    private static final int BORDER = 0xffe8e3f4;
    private static final int RED = 0xffa02837;
    private static final int PICK_PDF = 10;
    private static final int SAVE_FILE = 11;
    private static final int PERMISSION_SIM = 12;

    private final ExecutorService worker = Executors.newFixedThreadPool(2);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayList<JSONObject> documents = new ArrayList<>();
    private final Runnable showProgress = () -> {
        if (this.busy) this.activityIndicator.setVisibility(View.VISIBLE);
    };
    private final Runnable pollInvitations = this::pollInvitationState;
    private Credentials credentials;
    private Credentials deviceRequestCredentials;
    private Api api;
    private String accountPhone;
    private String role;
    private String fullName;
    private LinearLayout page;
    private LinearLayout navigationBar;
    private LinearLayout dashboardFilters, dashboardResults;
    private final Runnable searchDocuments = this::applyDocumentSearch;
    private LinearLayout workspace;
    private AuthBackdrop loginBackground;
    private LinearLayout brandBar;
    private TextView brandTitle;
    private ScrollView pageScroll;
    private View activityIndicator;
    private String screen, next, draftId, exportPath;
    private String query = "", filter = "all", navigationSelection;
    private JSONObject counts, team, invitationList;
    private int journalScroll;
    private int requestGeneration;
    private JSONObject selected;
    private byte[] previewPdf;
    private Uri draftPdf;
    private String draftFileName;
    private EditText draftTitle, draftRecipient, draftPhone;
    private TextView draftFilename;
    private CheckBox draftIdentity;
    private DeliveryControls draftDelivery;
    private boolean busy, resumed, checkingInvitations;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        credentials = new Credentials(this);
        deviceRequestCredentials = new Credentials(this, "staff-device-request");
        layout("entry", false);
        append(page, text("Вход для сотрудников", 26, INK, true), 0);
        append(page, text("Для входа нужен номер телефона, указанный на SIM.", 15, MUTED, false), 10);
        if (hasSimPermissions()) {
            selectSim();
        } else {
            requestPermissions(SimPhone.PERMISSIONS, PERMISSION_SIM);
        }
    }

    private boolean hasSimPermissions() {
        for (String permission : SimPhone.PERMISSIONS) {
            if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request != PERMISSION_SIM) return;
        if (hasSimPermissions()) selectSim();
        else finishAndRemoveTask();
    }

    private void selectSim() {
        List<String> numbers;
        try {
            numbers = SimPhone.numbers(this);
        } catch (RuntimeException error) {
            numbers = java.util.Collections.emptyList();
        }
        if (numbers.isEmpty()) {
            layout("entry", false);
            append(page, text("Номер SIM недоступен", 26, INK, true), 0);
            append(page, text("Android не получил с SIM российский номер +7. Проверьте SIM и повторите.", 15, MUTED, false), 10);
            append(page, button("Повторить", true, this::selectSim), 18);
            return;
        }
        if (numbers.size() == 1) {
            choosePhone(numbers.get(0));
            return;
        }
        layout("entry", false);
        append(page, text("Выберите номер SIM", 26, INK, true), 0);
        for (String number : numbers) {
            append(page, button(number, false, () -> choosePhone(number)), 12);
        }
    }

    private void choosePhone(String number) {
        accountPhone = number;
        layout("entry", false);
        append(page, text("Вход для сотрудников", 26, INK, true), 0);
        append(page, text(number, 15, MUTED, false), 10);
        append(page, button("Проверить номер", true, this::resolveAccount), 18);
        resolveAccount();
    }

    private void resolveAccount() {
        String number = accountPhone;
        run(() -> {
            String saved = "";
            if (number.equals(credentials.phone())) {
                try {
                    saved = credentials.token();
                } catch (Exception error) {
                    credentials.clear();
                }
            }
            if (!saved.isEmpty()) {
                try {
                    JSONObject session = new Api(saved).json("/api/session", null);
                    if (number.equals(session.optString("phone"))) return session.put("token", saved);
                } catch (Api.ApiException error) {
                    if (error.status != 401) throw error;
                }
                credentials.clear();
            }
            if (number.equals(deviceRequestCredentials.phone())) {
                return checkDeviceRequest(number, false);
            }
            return new JSONObject();
        }, this::displayAccess);
    }

    private void showAuth() {
        layout("login", false);
        LinearLayout welcome = gradientCard();
        append(page, welcome, 3);
        gradientHeading(welcome, "Вход для сотрудников", "team", 25);
        append(welcome, text("Номер SIM · " + accountPhone, 14, 0xfff0eaff, false), 8);
        LinearLayout box = card(0xaaffffff, 0xcaffffff, 17);
        append(page, box, 13);
        loginBackground.setForm(box, pageScroll);
        append(box, text("Администратор один раз подтвердит это устройство.", 15, INK, false), 0);
        append(box, button("Запросить доступ", true, () -> {
            String number = accountPhone;
            run(() -> checkDeviceRequest(number, true), this::displayAccess);
        }), 12);
        append(box, button("У меня есть приглашение", false, this::showInvitationAuth), 8);
    }

    private JSONObject checkDeviceRequest(String number, boolean create) throws Exception {
        String proof = number.equals(deviceRequestCredentials.phone()) ? deviceRequestCredentials.token() : "";
        if (create && proof.isEmpty()) {
            byte[] bytes = new byte[32];
            new java.security.SecureRandom().nextBytes(bytes);
            proof = android.util.Base64.encodeToString(bytes,
                    android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING);
            deviceRequestCredentials.save(number, proof);
        }
        if (proof.isEmpty()) return new JSONObject();
        JSONObject request = new JSONObject().put("phone", number).put("proof", proof);
        JSONObject result = new Api(null).json(create ? "/api/auth/device-request" : "/api/auth/device-status", request);
        if (result.has("token")) {
            try {
                credentials.save(number, result.getString("token"));
                deviceRequestCredentials.clear();
            } catch (Exception error) {
                result.put("rememberFailed", true);
            }
        } else if (!"pending".equals(result.optString("state"))) {
            deviceRequestCredentials.clear();
        }
        return result;
    }

    private void displayAccess(JSONObject result) {
        if (result.has("token")) {
            enter(result);
            return;
        }
        String state = result.optString("state");
        if (!"pending".equals(state)) {
            showAuth();
            if ("denied".equals(state)) notifyUser("Администратор отклонил заявку.");
            if ("unavailable".equals(state)) notifyUser("Заявка недоступна. Попробуйте снова или обратитесь к администратору.");
            return;
        }
        if ("device-wait".equals(screen)) return;
        layout("device-wait", false);
        LinearLayout box = card(0xaaffffff, 0xcaffffff, 17);
        append(page, box, 13);
        loginBackground.setForm(box, pageScroll);
        append(box, text("Ждём подтверждения", 23, INK, true), 0);
        append(box, text("Сообщите администратору номер заявки. Вход откроется автоматически.", 15, INK, false), 8);
        append(box, text("Заявка · " + result.optString("reference"), 20, INK, true), 10);
        append(box, button("У меня есть приглашение", false, this::showInvitationAuth), 12);
    }

    private void showInvitationAuth() {
        layout("login", false);
        LinearLayout welcome = gradientCard();
        append(page, welcome, 3);
        gradientHeading(welcome, "Вход по приглашению", "team", 25);
        append(welcome, text("Номер SIM · " + accountPhone, 14, 0xfff0eaff, false), 8);
        LinearLayout box = card(0xaaffffff, 0xcaffffff, 17);
        append(page, box, 13);
        loginBackground.setForm(box, pageScroll);
        EditText code = field(box, "Код администратора", "Код из приглашения",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, 32);
        EditText name = field(box, "ФИО", "Фамилия, имя, отчество",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS, 120);
        append(box, button("Активировать доступ", true, () -> {
            String invite = code.getText().toString().trim();
            String enteredName = name.getText().toString().trim();
            if (invite.isEmpty() || enteredName.isEmpty()) {
                notifyUser("Введите ФИО и код администратора.");
                return;
            }
            hideKeyboard();
            run(() -> {
                JSONObject request = new JSONObject().put("phone", accountPhone).put("code", invite).put("fullName", enteredName);
                JSONObject session = new Api(null).json("/api/auth/register", request);
                credentials.clear();
                try {
                    credentials.save(accountPhone, session.getString("token"));
                } catch (Exception error) {
                    session.put("rememberFailed", true);
                }
                return session;
            }, this::enter);
        }), 12);
    }

    private void enter(JSONObject session) {
        if (!session.optBoolean("rememberFailed")) deviceRequestCredentials.clear();
        api = new Api(session.optString("token"));
        role = session.optString("role");
        fullName = session.isNull("fullName") ? "" : session.optString("fullName");
        clearWorkspace();
        showDashboard();
        if (session.optBoolean("rememberFailed")) notifyUser("Сеанс не удалось запомнить на этом устройстве.");
        refresh(null, false);
    }

    private void logout() {
        run(() -> api.json("/api/session/logout", new JSONObject()), result -> resetSession());
    }

    private void resetSession() {
        credentials.clear();
        api = null;
        role = null;
        fullName = null;
        clearWorkspace();
        choosePhone(accountPhone);
    }

    private void clearWorkspace() {
        documents.clear();
        selected = counts = team = invitationList = null;
        next = null;
        journalScroll = 0;
        navigationSelection = null;
        previewPdf = null;
        query = "";
        filter = "all";
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        main.post(pollInvitations);
    }

    @Override protected void onPause() {
        resumed = false;
        main.removeCallbacks(pollInvitations);
        super.onPause();
    }

    @Override protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        worker.shutdownNow();
        super.onDestroy();
    }

    private int dp(float value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }

    private GradientDrawable shape(int color, int radius, int border) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        if (border != 0) shape.setStroke(dp(1), border);
        return shape;
    }

    private void clickable(View view, int color, int radius, int border) {
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x235b35dc), shape(color, radius, border), null));
    }

    private LinearLayout vertical() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private LinearLayout row() {
        LinearLayout view = new LinearLayout(this);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        view.setIncludeFontPadding(false);
        view.setLineSpacing(dp(2), 1f);
        return view;
    }

    private void append(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        parent.addView(child, params);
    }

    private LinearLayout card(int color, int border, int inset) {
        LinearLayout card = vertical();
        card.setPadding(dp(inset), dp(inset), dp(inset), dp(inset));
        card.setBackground(shape(api != null && color == SURFACE ? 0xeaffffff : color, 19, border));
        return card;
    }

    private LinearLayout gradientCard() {
        LinearLayout panel = card(ACCENT, 0, 18);
        GradientDrawable gradient = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xff2349cc, 0xff6237dd, 0xffa126bc});
        gradient.setCornerRadius(dp(24));
        panel.setBackground(gradient);
        return panel;
    }

    private void gradientHeading(LinearLayout panel, String title, String icon, int size) {
        LinearLayout heading = row();
        heading.addView(text(title, size, Color.WHITE, true), new LinearLayout.LayoutParams(0, -2, 1));
        EdoIcon image = new EdoIcon(this, icon, Color.WHITE);
        image.setBackground(shape(0x2cffffff, 18, 0));
        image.setPadding(dp(11), dp(11), dp(11), dp(11));
        LinearLayout.LayoutParams iconWidth = new LinearLayout.LayoutParams(dp(50), dp(50));
        iconWidth.leftMargin = dp(9);
        heading.addView(image, iconWidth);
        append(panel, heading, 0);
    }

    private Button button(String title, boolean primary, Runnable action) {
        Button button = new Button(this);
        button.setText(title);
        button.setAllCaps(false);
        button.setTextSize(14);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setTextColor(primary ? Color.WHITE : ACCENT);
        button.setMinHeight(dp(49));
        button.setMinimumHeight(dp(49));
        button.setPadding(dp(10), dp(10), dp(10), dp(10));
        button.setStateListAnimator(null);
        clickable(button, primary ? ACCENT : LIGHT_ACCENT, 17, 0);
        button.setOnClickListener(view -> {
            if (!busy) action.run();
        });
        return button;
    }

    private void layout(String screenName, boolean navigation) {
        if (page == null) buildWorkspace();
        boolean showLoginBackground = "login".equals(screenName) || "device-wait".equals(screenName) || api != null;
        loginBackground.setFullBlur(api != null);
        loginBackground.setVisibility(showLoginBackground ? View.VISIBLE : View.GONE);
        loginBackground.setForm(null, null);
        workspace.setBackgroundColor(showLoginBackground ? Color.TRANSPARENT : BG);
        brandBar.setBackgroundColor(showLoginBackground ? Color.TRANSPARENT : BG);
        brandTitle.setTextColor(showLoginBackground ? Color.WHITE : INK);
        getWindow().setStatusBarColor(showLoginBackground ? Color.TRANSPARENT : BG);
        getWindow().setNavigationBarColor(showLoginBackground ? Color.TRANSPARENT : SURFACE);
        if (Build.VERSION.SDK_INT >= 29) {
            getWindow().setNavigationBarContrastEnforced(!showLoginBackground);
        }
        int windowFlags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
        if (!showLoginBackground) {
            windowFlags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        getWindow().getDecorView().setSystemUiVisibility(windowFlags);
        boolean sameScreen = screenName.equals(screen);
        int scroll = sameScreen ? pageScroll.getScrollY() : 0;
        if (!sameScreen && "dashboard".equals(screen)) journalScroll = pageScroll.getScrollY();
        if (!sameScreen && "dashboard".equals(screenName)) scroll = journalScroll;
        screen = screenName;
        if (!"dashboard".equals(screenName)) main.removeCallbacks(searchDocuments);
        page.removeAllViews();
        if (navigation && !screenName.equals(navigationSelection)) {
            navigationBar.removeAllViews();
            addNavigation(navigationBar, screenName);
            navigationSelection = screenName;
        }
        navigationBar.setVisibility(navigation ? View.VISIBLE : View.GONE);
        if (!sameScreen) page.requestFocus();
        restoreScroll(screenName, scroll);
    }

    private void restoreScroll(String target, int position) {
        pageScroll.post(() -> {
            if (target.equals(screen)) pageScroll.scrollTo(0, position);
        });
    }

    private void buildWorkspace() {
        LinearLayout root = vertical();
        workspace = root;
        root.setBackgroundColor(BG);
        LinearLayout bar = row();
        brandBar = bar;
        bar.setBackgroundColor(BG);
        bar.setPadding(dp(18), dp(9), dp(18), dp(8));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.brand);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        bar.addView(logo, new LinearLayout.LayoutParams(dp(39), dp(39)));
        TextView brand = text("Kvartal Group ЭДО", 16, INK, true);
        brandTitle = brand;
        LinearLayout.LayoutParams weight = new LinearLayout.LayoutParams(0, -2, 1);
        weight.leftMargin = dp(10);
        bar.addView(brand, weight);
        append(root, bar, 0);
        pageScroll = new ScrollView(this);
        pageScroll.setFillViewport(true);
        pageScroll.setOnScrollChangeListener((view, x, y, previousX, previousY) -> loginBackground.invalidate());
        page = vertical();
        page.setPadding(dp(18), dp(8), dp(18), dp(24));
        page.setFocusableInTouchMode(true);
        pageScroll.addView(page, new ScrollView.LayoutParams(-1, -2));
        root.addView(pageScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        navigationBar = vertical();
        append(root, navigationBar, 0);
        FrameLayout shell = new FrameLayout(this);
        loginBackground = new AuthBackdrop(this, bar);
        loginBackground.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        loginBackground.setVisibility(View.GONE);
        shell.addView(loginBackground, new FrameLayout.LayoutParams(-1, -1));
        shell.addView(root, new FrameLayout.LayoutParams(-1, -1));
        ProgressBar progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        progress.setIndeterminateTintList(ColorStateList.valueOf(ACCENT));
        progress.setContentDescription("Выполняем запрос");
        progress.setVisibility(View.INVISIBLE);
        shell.addView(progress, new FrameLayout.LayoutParams(-1, dp(4), Gravity.TOP));
        activityIndicator = progress;
        shell.setOnApplyWindowInsetsListener((view, insets) -> {
            applyWorkspaceInsets(insets);
            return insets;
        });
        setContentView(shell);
    }

    private void applyWorkspaceInsets(WindowInsets insets) {
        int left = insets.getSystemWindowInsetLeft();
        int top = insets.getSystemWindowInsetTop();
        int right = insets.getSystemWindowInsetRight();
        int bottom = insets.getSystemWindowInsetBottom();
        int navigationBottom = insets.getStableInsetBottom();
        if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            left = safe.left;
            top = safe.top;
            right = safe.right;
            bottom = safe.bottom;
            navigationBottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
        }
        workspace.setPadding(left, top, right, bottom);
        loginBackground.setNavigationBottom(navigationBottom);
    }

    private void addNavigation(LinearLayout root, String active) {
        LinearLayout units = row();
        units.setPadding(dp(8), dp(6), dp(8), dp(7));
        addTab(units, "Документы", "dashboard", active, this::openDocuments);
        if ("admin".equals(role)) addTab(units, "Команда", "team", active, this::loadTeam);
        addTab(units, "Профиль", "profile", active, this::showProfile);
        append(root, units, 0);
    }

    private void addTab(LinearLayout parent, String title, String target, String active, Runnable open) {
        boolean selected = target.equals(active);
        int color = selected ? ACCENT : MUTED;
        LinearLayout tab = vertical();
        tab.setGravity(Gravity.CENTER);
        tab.setPadding(dp(2), dp(6), dp(2), dp(6));
        tab.setMinimumHeight(dp(52));
        clickable(tab, glassFill(selected ? LIGHT_ACCENT : SURFACE), 13, 0);
        EdoIcon icon = new EdoIcon(this, target, color);
        tab.addView(icon, new LinearLayout.LayoutParams(dp(21), dp(21)));
        TextView label = text(title, 11, color, selected);
        label.setGravity(Gravity.CENTER);
        append(tab, label, 4);
        tab.setSelected(selected);
        tab.setFocusable(true);
        tab.setOnClickListener(view -> { if (!busy && !selected) open.run(); });
        LinearLayout.LayoutParams width = new LinearLayout.LayoutParams(0, -2, 1);
        width.leftMargin = dp(2);
        width.rightMargin = dp(2);
        parent.addView(tab, width);
    }

    private int glassFill(int color) {
        return (color & 0x00ffffff) | 0xae000000;
    }

    private EditText field(LinearLayout box, String label, String hint, int type, int max) {
        TextView caption = text(label, 14, INK, true);
        append(box, caption, 15);
        EditText field = new EditText(this);
        field.setId(View.generateViewId());
        caption.setLabelFor(field.getId());
        field.setHint(hint);
        field.setSingleLine(true);
        field.setInputType(type);
        if ((type & InputType.TYPE_MASK_VARIATION) == InputType.TYPE_TEXT_VARIATION_PASSWORD) {
            field.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
            field.setImeOptions(field.getImeOptions() | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        }
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(max)});
        field.setTextSize(15);
        field.setTextColor(INK);
        field.setHintTextColor(MUTED);
        field.setBackground(shape(0xfffaf9ff, 14, BORDER));
        field.setPadding(dp(12), dp(12), dp(12), dp(12));
        field.setMinHeight(dp(48));
        append(box, field, 6);
        return field;
    }

    private void showDashboard() {
        layout("dashboard", true);
        LinearLayout intro = gradientCard();
        append(page, intro, 1);
        gradientHeading(intro, "Документы", "signing", 29);
        String description = "Отправка и контроль подписей";
        append(intro, text(description, 13, 0xfff0eaff, false), 8);
        Button create = button("＋  Новый документ", false, this::showNew);
        create.setTextColor(ACCENT);
        clickable(create, Color.WHITE, 13, 0);
        append(intro, create, 15);
        addSearch();
        dashboardFilters = vertical();
        append(page, dashboardFilters, 0);
        dashboardResults = vertical();
        append(page, dashboardResults, 0);
        renderDashboardResults();
    }

    private void renderDashboardResults() {
        dashboardFilters.removeAllViews();
        dashboardResults.removeAllViews();
        addFilters();
        LinearLayout heading = row();
        heading.addView(text("Журнал", 21, INK, true), new LinearLayout.LayoutParams(0, -2, 1));
        Button reload = button("Обновить", false, () -> refresh(null, true));
        reload.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        clickable(reload, Color.TRANSPARENT, 13, 0);
        heading.addView(reload);
        append(dashboardResults, heading, 10);
        if (counts != null && documents.isEmpty()) {
            boolean initial = "all".equals(filter) && query.isEmpty();
            append(dashboardResults, emptyCard("dashboard", initial ? "Пока нет документов" : "Документы не найдены",
                    initial ? "Загрузите PDF, чтобы отправить его клиенту на подпись." : "Измените запрос или выберите другой статус.",
                    glassFill(SURFACE)), 9);
        }
        for (JSONObject doc : documents) {
            LinearLayout item = card(SURFACE, BORDER, 15);
            clickable(item, glassFill(SURFACE), 19, BORDER);
            item.setFocusable(true);
            item.setOnClickListener(view -> { if (!busy) openDetails(doc); });
            LinearLayout header = row();
            EdoIcon icon = new EdoIcon(this, "dashboard", ACCENT);
            icon.setBackground(shape(LIGHT_ACCENT, 9, 0));
            icon.setPadding(dp(7), dp(7), dp(7), dp(7));
            header.addView(icon, new LinearLayout.LayoutParams(dp(36), dp(36)));
            TextView title = text(doc.optString("title"), 17, INK, true);
            LinearLayout.LayoutParams titleWeight = new LinearLayout.LayoutParams(0, -2, 1);
            titleWeight.leftMargin = dp(10);
            header.addView(title, titleWeight);
            header.addView(text("›", 23, MUTED, false));
            append(item, header, 0);
            append(item, text(doc.optString("recipient"), 14, MUTED, false), 9);
            LinearLayout footer = row();
            TextView date = text(date(doc.optLong("created")), 12, MUTED, false);
            footer.addView(date, new LinearLayout.LayoutParams(0, -2, 1));
            footer.addView(statusBadge(doc));
            append(item, footer, 10);
            append(dashboardResults, item, 9);
        }
        if (next != null) {
            Button more = button("Загрузить ещё", false, () -> refresh(next, true));
            clickable(more, glassFill(LIGHT_ACCENT), 17, 0);
            append(dashboardResults, more, 12);
        }
    }

    private void addSearch() {
        EditText search = new EditText(this);
        search.setSingleLine(true);
        search.setHint("Название, клиент или телефон");
        search.setContentDescription("Поиск документов");
        search.setText(query);
        search.setTextSize(14);
        search.setTextColor(INK);
        search.setHintTextColor(MUTED);
        search.setBackground(shape(glassFill(SURFACE), 13, BORDER));
        search.setPadding(dp(12), 0, dp(10), 0);
        search.setImeOptions(EditorInfo.IME_ACTION_DONE);
        search.setMinHeight(dp(48));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                String updated = text.toString().trim();
                if (query.equals(updated)) return;
                query = updated;
                next = null;
                main.removeCallbacks(searchDocuments);
                main.postDelayed(searchDocuments, 300);
            }
            @Override public void afterTextChanged(Editable text) {}
        });
        append(page, search, 13);
    }

    private void applyDocumentSearch() {
        if (!"dashboard".equals(screen) || api == null) return;
        if (busy) main.postDelayed(searchDocuments, 150);
        else refresh(null, true);
    }

    private void addFilters() {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout strips = row();
        scroll.addView(strips);
        String[] states = {"all", "pending", "signed", "draft", "expired", "cancelled"};
        String[] labels = {"Все", "Ожидают", "Подписаны", "Черновики", "Истекли", "Отозваны"};
        int selectedIndex = 0;
        for (int i = 0; i < states.length; i++) {
            String state = states[i];
            boolean selected = filter.equals(state);
            if (selected) selectedIndex = i;
            String label = labels[i] + (counts == null ? "" : "  " + counts.optInt(state));
            Button chip = button(label, selected, () -> {
                filter = state;
                refresh(null, false);
            });
            chip.setMinimumHeight(dp(43));
            chip.setMinHeight(dp(43));
            clickable(chip, glassFill(selected ? ACCENT : SURFACE), selected ? 17 : 12, selected ? 0 : BORDER);
            chip.setSelected(selected);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
            params.rightMargin = dp(6);
            strips.addView(chip, params);
        }
        View active = strips.getChildAt(selectedIndex);
        scroll.post(() -> scroll.scrollTo(Math.max(0, active.getRight() - scroll.getWidth()), 0));
        append(dashboardFilters, scroll, 10);
    }

    private void emptyState(String icon, String title, String hint) {
        append(page, emptyCard(icon, title, hint, SURFACE), 9);
    }

    private LinearLayout emptyCard(String icon, String title, String hint, int fill) {
        LinearLayout empty = card(fill, BORDER, 16);
        EdoIcon symbol = new EdoIcon(this, icon, ACCENT);
        symbol.setBackground(shape(LIGHT_ACCENT, 13, 0));
        symbol.setPadding(dp(10), dp(10), dp(10), dp(10));
        empty.addView(symbol, new LinearLayout.LayoutParams(dp(43), dp(43)));
        append(empty, text(title, 17, INK, true), 11);
        append(empty, text(hint, 14, MUTED, false), 6);
        return empty;
    }

    private TextView statusBadge(JSONObject doc) {
        int color = statusColor(doc);
        TextView label = text(statusLabel(doc), 11, color, true);
        label.setBackground(shape(Color.argb(18, Color.red(color), Color.green(color), Color.blue(color)), 10, 0));
        label.setPadding(dp(8), dp(6), dp(8), dp(6));
        return label;
    }

    private void createStaffCode(String phone) {
        run(() -> api.json("/api/staff/invite", new JSONObject().put("phone", phone)), result -> {
            String code = result.optString("code");
            new AlertDialog.Builder(this).setTitle("Код для сотрудника")
                    .setMessage(code + (phone == null ? "" : "\n" + phone)
                            + "\n\nКод действует сутки. Использовать его можно один раз.")
                    .setNegativeButton("Закрыть", null)
                    .setPositiveButton("Скопировать", (dialog, which) -> copySensitive("Код для сотрудника", code))
                    .setOnDismissListener(dialog -> loadTeam()).show();
        });
    }

    private TextView banner(String value) {
        TextView banner = text(value, 12, ACCENT, true);
        banner.setBackground(shape(LIGHT_ACCENT, 11, 0));
        banner.setPadding(dp(11), dp(10), dp(11), dp(10));
        return banner;
    }

    private void openDocuments() {
        showDashboard();
        refresh(null, true);
    }

    private void refresh(String cursor, boolean preserveScroll) {
        String requestedQuery = query;
        Uri.Builder request = new Uri.Builder().path("/api/documents")
                .appendQueryParameter("status", filter).appendQueryParameter("q", requestedQuery);
        if (cursor != null) request.appendQueryParameter("before", cursor);
        run(() -> api.json(request.build().toString(), null), list -> {
            if (!requestedQuery.equals(query)) return;
            setList(list, cursor != null);
            if ("dashboard".equals(screen)) renderDashboardResults();
            else showDashboard();
            if (!preserveScroll) restoreScroll("dashboard", 0);
        });
    }

    private void setList(JSONObject list, boolean append) {
        if (!append) documents.clear();
        counts = list.optJSONObject("counts");
        next = list.isNull("next") ? null : list.optString("next", null);
        readItems(documents, list.optJSONArray("documents"));
    }

    private void readItems(ArrayList<JSONObject> target, JSONArray items) {
        for (int index = 0; items != null && index < items.length(); index++) {
            JSONObject item = items.optJSONObject(index);
            if (item != null) target.add(item);
        }
    }

    private void loadTeam() {
        if (!"team".equals(screen)) showTeam();
        run(() -> api.json("/api/staff", null), result -> updateTeam("team", result));
    }

    private void updateTeam(String target, JSONObject result) {
        boolean codes = "codes".equals(target);
        JSONObject previous = codes ? invitationList : team;
        if (target.equals(screen) && previous != null && previous.toString().equals(result.toString())) return;
        if (codes) {
            invitationList = result;
            showInvitationCodes(result.optJSONArray("codes"));
        } else {
            team = result;
            showTeam();
        }
    }

    private void pollInvitationState() {
        if (!resumed) return;
        main.postDelayed(pollInvitations, 4000);
        if (api == null && "device-wait".equals(screen)) {
            pollDeviceRequest();
            return;
        }
        if (busy || checkingInvitations || api == null || !"admin".equals(role)
                || !("team".equals(screen) || "codes".equals(screen))) return;
        Api session = api;
        String target = screen;
        int generation = requestGeneration;
        String path = "codes".equals(target) ? "/api/staff/invitations" : "/api/staff";
        checkingInvitations = true;
        worker.execute(() -> {
            JSONObject result;
            try {
                result = session.json(path, null);
            } catch (Exception ignored) {
                result = null;
            }
            JSONObject fresh = result;
            main.post(() -> {
                checkingInvitations = false;
                if (fresh != null && resumed && !busy && api == session
                        && requestGeneration == generation && target.equals(screen)) {
                    updateTeam(target, fresh);
                }
            });
        });
    }

    private void pollDeviceRequest() {
        if (busy || checkingInvitations) return;
        checkingInvitations = true;
        String number = accountPhone;
        int generation = requestGeneration;
        worker.execute(() -> {
            JSONObject result;
            try {
                result = checkDeviceRequest(number, false);
            } catch (Exception ignored) {
                result = null;
            }
            JSONObject fresh = result;
            main.post(() -> {
                checkingInvitations = false;
                if (fresh != null && api == null && "device-wait".equals(screen)
                        && requestGeneration == generation && number.equals(accountPhone)) {
                    displayAccess(fresh);
                }
            });
        });
    }

    private void showTeam() {
        layout("team", true);
        append(page, text("Команда", 28, INK, true), 0);
        LinearLayout requests = card(SURFACE, BORDER, 16);
        append(page, requests, 14);
        append(requests, text("Запросы доступа", 19, INK, true), 0);
        JSONArray pending = team == null ? null : team.optJSONArray("deviceRequests");
        if (pending == null || pending.length() == 0) {
            append(requests, text("Нет заявок на подтверждение", 14, MUTED, false), 8);
        }
        for (int index = 0; pending != null && index < pending.length(); index++) {
            JSONObject request = pending.optJSONObject(index);
            if (request == null) continue;
            String id = request.optString("id");
            String reference = id.substring(0, 8).toUpperCase(java.util.Locale.ROOT);
            String number = request.optString("phone");
            String name = request.isNull("fullName") ? number : request.optString("fullName");
            LinearLayout item = card(SURFACE, BORDER, 12);
            append(requests, item, 8);
            append(item, text(name, 17, INK, true), 0);
            append(item, text(number + " · " + reference, 14, MUTED, false), 4);
            append(item, button("Подтвердить", true, () -> new AlertDialog.Builder(this)
                    .setTitle("Подтвердить устройство?")
                    .setMessage("Свяжитесь с сотрудником по известному вам контакту и сверьте номер заявки " + reference + ".")
                    .setPositiveButton("Подтвердить", (dialog, which) -> decideDeviceRequest(id, "approved"))
                    .setNegativeButton("Отмена", null).show()), 8);
            append(item, button("Отклонить", false, () -> decideDeviceRequest(id, "denied")), 4);
        }
        LinearLayout invite = card(SURFACE, BORDER, 16);
        append(page, invite, 14);
        append(invite, text("Приглашения", 19, INK, true), 0);
        if (team != null) append(invite, text("Действующих кодов · " + team.optInt("activeInvitations"), 14, MUTED, false), 8);
        append(invite, button("Создать код для нового номера", true, () -> createStaffCode(null)), 14);
        append(invite, button("Действующие коды", false, this::loadInvitationCodes), 8);
        append(page, button("Обновить команду", false, this::loadTeam), 10);
        JSONArray members = team == null ? null : team.optJSONArray("members");
        for (int i = 0; members != null && i < members.length(); i++) {
            JSONObject member = members.optJSONObject(i);
            LinearLayout item = card(SURFACE, BORDER, 15);
            append(item, text(roleLabel(member.optString("role")), 13, ACCENT, true), 0);
            if (!member.isNull("fullName")) append(item, text(member.optString("fullName"), 17, INK, true), 7);
            String number = member.optString("phone");
            append(item, text(number, 17, INK, true), 7);
            if (!member.isNull("email")) append(item, text(member.optString("email"), 14, MUTED, false), 6);
            append(item, button("Создать код для номера", false, () -> createStaffCode(number)), 8);
            append(page, item, 10);
        }
    }

    private void decideDeviceRequest(String id, String decision) {
        run(() -> {
            api.json("/api/staff/device-requests/" + id + "/" + decision, new JSONObject());
            return api.json("/api/staff", null);
        }, result -> updateTeam("team", result));
    }

    private void loadInvitationCodes() {
        run(() -> api.json("/api/staff/invitations", null), result -> updateTeam("codes", result));
    }

    private void showInvitationCodes(JSONArray invitations) {
        layout("codes", false);
        append(page, button("← Команда", false, this::loadTeam), 0);
        append(page, text("Действующие коды", 27, INK, true), 16);
        if (invitations == null || invitations.length() == 0) {
            emptyState("team", "Активных кодов нет", "Новый код можно создать во вкладке «Команда».");
            return;
        }
        for (int index = 0; index < invitations.length(); index++) {
            JSONObject invite = invitations.optJSONObject(index);
            String code = invite.isNull("code") ? "" : invite.optString("code");
            LinearLayout item = card(SURFACE, BORDER, 15);
            append(item, text(code.isEmpty() ? "Код создан прежней версией" : code, 16, INK, true), 0);
            if (!invite.isNull("phone")) append(item, text(invite.optString("phone"), 14, MUTED, false), 6);
            append(item, text("Действует до " + date(invite.optLong("expires")), 13, MUTED, false), 9);
            LinearLayout actions = row();
            if (!code.isEmpty()) addSideAction(actions, "Копировать", () -> copySensitive("Код сотрудника", code));
            addSideAction(actions, "Удалить", () -> new AlertDialog.Builder(this)
                    .setTitle("Удалить код?")
                    .setMessage("Сотрудник больше не сможет использовать это приглашение.")
                    .setNegativeButton("Отмена", null)
                    .setPositiveButton("Удалить", (dialog, which) -> run(() -> api.json(
                            "/api/staff/invitations/" + invite.optString("id") + "/revoke", new JSONObject()),
                            result -> loadInvitationCodes())).show());
            append(item, actions, 11);
            append(page, item, 12);
        }
    }

    private void showProfile() {
        layout("profile", true);
        append(page, text("Профиль", 28, INK, true), 0);
        LinearLayout account = card(SURFACE, BORDER, 16);
        append(page, account, 14);
        ImageView brand = new ImageView(this);
        brand.setImageResource(R.drawable.brand_lockup);
        brand.setScaleType(ImageView.ScaleType.FIT_CENTER);
        account.addView(brand, new LinearLayout.LayoutParams(-1, dp(119)));
        append(account, text(roleLabel(role), 13, ACCENT, true), 5);
        if (fullName != null && !fullName.isEmpty()) append(account, text(fullName, 20, INK, true), 8);
        append(account, text(accountPhone, 20, INK, true), 8);
        try {
            String version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            append(account, text("Версия " + version, 13, MUTED, false), 12);
        } catch (PackageManager.NameNotFoundException ignored) {
            // The package manager can omit metadata for a package being replaced.
        }
        append(page, button("Выйти из аккаунта", false, this::logout), 14);
    }

    private String roleLabel(String currentRole) {
        return "admin".equals(currentRole) ? "Администратор" : "Сотрудник";
    }

    private void showNew() {
        layout("new", false);
        draftPdf = null;
        draftFileName = null;
        draftId = null;
        append(page, button("← К документам", false, this::returnToDocuments), 0);
        LinearLayout form = card(SURFACE, BORDER, 17);
        append(page, form, 14);
        append(form, text("Новый документ", 27, INK, true), 0);
        draftPhone = field(form, "Телефон клиента", "+7 900 000-00-00", InputType.TYPE_CLASS_PHONE, 25);
        append(form, button("Выбрать PDF", false, () -> {
            hideKeyboard();
            Intent request = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/pdf");
            request.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(request, PICK_PDF);
        }), 17);
        draftFilename = text("PDF до 10 МиБ", 13, MUTED, false);
        append(form, draftFilename, 7);
        draftTitle = field(form, "Название · необязательно", "По умолчанию имя файла",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, 120);
        draftRecipient = field(form, "ФИО клиента · необязательно", "Фамилия, имя, отчество",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS, 120);
        draftIdentity = new CheckBox(this);
        draftIdentity.setText("Я установил личность клиента и проверил его номер.");
        append(form, draftIdentity, 12);
        LinearLayout delivery = card(SURFACE, BORDER, 17);
        append(page, delivery, 11);
        draftDelivery = new DeliveryControls(delivery, "telegram");
        append(delivery, button("Отправить на подпись", true, () -> submitDocument(true)), 15);
        append(delivery, button("Сохранить черновик", false, () -> submitDocument(false)), 8);
    }

    private final class DeliveryControls {
        final RadioButton telegram;
        final CheckBox includeTitle;

        DeliveryControls(LinearLayout parent, String selected) {
            append(parent, text("Мессенджер получателя", 17, INK, true), 0);
            RadioGroup choices = new RadioGroup(MainActivity.this);
            choices.setOrientation(LinearLayout.HORIZONTAL);
            telegram = new RadioButton(MainActivity.this);
            telegram.setId(View.generateViewId());
            telegram.setText("Telegram");
            RadioButton max = new RadioButton(MainActivity.this);
            max.setId(View.generateViewId());
            max.setText("MAX");
            choices.addView(telegram, new RadioGroup.LayoutParams(0, dp(48), 1));
            choices.addView(max, new RadioGroup.LayoutParams(0, dp(48), 1));
            choices.check("max".equals(selected) ? max.getId() : telegram.getId());
            append(parent, choices, 7);
            includeTitle = new CheckBox(MainActivity.this);
            includeTitle.setText("Добавить название документа в сообщение");
            includeTitle.setChecked(true);
            append(parent, includeTitle, 2);
        }

        String channel() {
            return telegram.isChecked() ? "telegram" : "max";
        }
    }

    private void submitDocument(boolean send) {
        String title = draftTitle.getText().toString().trim();
        String recipient = draftRecipient.getText().toString().trim();
        String phone = draftPhone.getText().toString().trim();
        if (!phone.replaceAll("[ ()-]", "").matches("(?:\\+?7|8)\\d{10}")) {
            notifyUser("Введите телефон клиента в формате +7.");
            return;
        }
        if (draftPdf == null) {
            notifyUser("Выберите файл PDF.");
            return;
        }
        if (!draftIdentity.isChecked()) {
            notifyUser("Подтвердите, что номер принадлежит клиенту.");
            return;
        }
        hideKeyboard();
        if (draftId == null) draftId = UUID.randomUUID().toString();
        String id = draftId;
        Uri source = draftPdf;
        String filename = draftFileName;
        String channel = draftDelivery.channel();
        boolean includeTitle = draftDelivery.includeTitle.isChecked();
        run(() -> {
            InputStream input = getContentResolver().openInputStream(source);
            if (input == null) throw new Api.ApiException("Не удалось прочитать выбранный PDF.");
            byte[] bytes = Api.read(input, Api.MAX_PDF);
            JSONObject payload = new JSONObject()
                    .put("id", id).put("title", title).put("filename", filename).put("recipient", recipient).put("phone", phone)
                    .put("identityConfirmed", true)
                    .put("pdf", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP));
            return api.json("/api/documents", payload);
        }, doc -> {
            openDetails(doc);
            if (send) sendInvitation(channel, includeTitle);
        });
    }

    private void returnToDocuments() {
        previewPdf = null;
        openDocuments();
    }

    private void openDetails(JSONObject doc) {
        selected = doc;
        showDetails();
    }

    private void showDetails() {
        layout("details", false);
        append(page, button("← К документам", false, this::returnToDocuments), 0);
        JSONObject doc = selected;
        String status = doc.optString("status");
        LinearLayout box = card(SURFACE, BORDER, 17);
        append(page, box, 14);
        box.addView(statusBadge(doc), new LinearLayout.LayoutParams(-2, -2));
        append(box, text(doc.optString("title"), 27, INK, true), 12);
        append(box, text(doc.optString("recipient"), 16, INK, true), 14);
        append(box, text(doc.optString("phone"), 14, MUTED, false), 6);
        append(box, text("Создан " + date(doc.optLong("created")), 13, MUTED, false), 12);
        if ("pending".equals(status)) {
            append(box, text("Ссылка действует до " + date(doc.optLong("expires")), 13, MUTED, false), 6);
        }
        if ("signed".equals(status)) {
            append(box, text("Подписано " + date(doc.optLong("signed")), 13, MUTED, false), 6);
        }
        LinearLayout files = card(SURFACE, BORDER, 15);
        append(page, files, 12);
        append(files, text("Файлы", 18, INK, true), 0);
        LinearLayout fileButtons = row();
        addSideAction(fileButtons, "Открыть PDF", () -> showPdf(0));
        addSideAction(fileButtons, "Сохранить PDF", () -> export("pdf", "application/pdf", safeTitle(doc) + ".pdf"));
        append(files, fileButtons, 12);
        if ("signed".equals(status)) {
            append(files, text("Сохраните исходный PDF вместе с протоколом подписи.", 13, MUTED, false), 11);
            append(files, button("Сохранить протокол подписи", false,
                    () -> export("evidence", "application/json", safeTitle(doc) + "-подпись.json")), 8);
        }
        if ("pending".equals(status) || "draft".equals(status) || "expired".equals(status)) {
            LinearLayout signing = card(SURFACE, BORDER, 15);
            append(page, signing, 12);
            append(signing, text("Подписание", 18, INK, true), 0);
            String channel = doc.optString("deliveryChannel");
            String delivery = doc.optString("delivery");
            if ("accepted".equals(delivery)) append(signing, text("Запрос принят провайдером · " + channelLabel(channel), 13, MUTED, false), 8);
            if ("preview".equals(delivery)) append(signing, text("Сообщение не доставлено", 13, MUTED, false), 8);
            if ("failed".equals(delivery)) append(signing, text("Приём провайдером не подтверждён", 13, RED, false), 8);
            append(signing, button("draft".equals(status) ? "Отправить на подпись" : "Отправить новый код",
                    true, () -> chooseDelivery(doc)), 10);
            if (!"draft".equals(status)) {
                append(signing, button("Отозвать ссылку", false, () -> new AlertDialog.Builder(this)
                        .setTitle("Отозвать ссылку?")
                        .setMessage("Клиент потеряет доступ к подписанию.")
                        .setNegativeButton("Отмена", null)
                        .setPositiveButton("Отозвать", (dialog, which) ->
                                run(() -> api.json(path() + "/cancel", new JSONObject()), this::openDetails))
                        .show()), 8);
            }
        }
        append(page, button("Обновить статус", false,
                () -> run(() -> api.json(path(), null), this::openDetails)), 12);
    }

    private void addSideAction(LinearLayout parent, String title, Runnable action) {
        LinearLayout.LayoutParams width = new LinearLayout.LayoutParams(0, -2, 1);
        if (parent.getChildCount() > 0) width.leftMargin = dp(7);
        parent.addView(button(title, false, action), width);
    }

    private void showPdf(int index) {
        String source = path() + "/pdf";
        run(() -> {
            if (previewPdf == null) previewPdf = api.download(source);
            return PdfPage.render(getCacheDir(), previewPdf, index);
        }, result -> {
            layout("pdf", false);
            append(page, button("← К карточке документа", false, this::closePdf), 0);
            append(page, text(selected.optString("title"), 20, INK, true), 13);
            append(page, text("Страница " + (result.index + 1) + " из " + result.count, 13, MUTED, false), 7);
            if (result.count > 1) {
                LinearLayout navigation = row();
                if (result.index > 0) addSideAction(navigation, "Предыдущая", () -> showPdf(result.index - 1));
                if (result.index + 1 < result.count) addSideAction(navigation, "Следующая", () -> showPdf(result.index + 1));
                append(page, navigation, 11);
            }
            ImageView image = new ImageView(this);
            image.setContentDescription("Страница документа " + (result.index + 1));
            image.setImageBitmap(result.image);
            image.setAdjustViewBounds(true);
            append(page, image, 12);
        });
    }

    private void closePdf() {
        previewPdf = null;
        showDetails();
    }

    private void chooseDelivery(JSONObject doc) {
        LinearLayout options = vertical();
        options.setPadding(dp(24), dp(16), dp(24), 0);
        DeliveryControls controls = new DeliveryControls(options, doc.optString("deliveryChannel"));
        if ("pending".equals(doc.optString("status"))) {
            append(options, text("После отправки предыдущий код перестанет действовать.", 13, MUTED, false), 10);
        }
        new AlertDialog.Builder(this).setTitle("Отправить код").setView(options)
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Отправить", (dialog, which) ->
                        sendInvitation(controls.channel(), controls.includeTitle.isChecked())).show();
    }

    private void sendInvitation(String channel, boolean includeTitle) {
        String target = path();
        run(() -> api.json(target + "/send", new JSONObject().put("channel", channel).put("includeTitle", includeTitle)), doc -> {
            openDetails(doc);
            if (doc.has("preview")) notifyUser("Канал доставки не подключён.");
            else notifyUser("Провайдер принял сообщение для " + channelLabel(channel) + ".");
        });
    }

    private String channelLabel(String channel) {
        return "max".equals(channel) ? "MAX" : "Telegram";
    }

    private void copySensitive(String label, String value) {
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        ClipData clip = ClipData.newPlainText(label, value);
        android.os.PersistableBundle extras = new android.os.PersistableBundle();
        extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
        clip.getDescription().setExtras(extras);
        clipboard.setPrimaryClip(clip);
        notifyUser("Скопировано.");
    }

    private String path() {
        return "/api/documents/" + selected.optString("id");
    }

    private String safeTitle(JSONObject doc) {
        return doc.optString("title", "Документ").replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    private void export(String type, String mime, String filename) {
        exportPath = path() + "/" + type;
        Intent request = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType(mime);
        request.addCategory(Intent.CATEGORY_OPENABLE);
        request.putExtra(Intent.EXTRA_TITLE, filename);
        startActivityForResult(request, SAVE_FILE);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (request == PICK_PDF && "new".equals(screen)) {
            draftPdf = uri;
            String filename = "Документ.pdf";
            try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) filename = cursor.getString(0);
            } catch (RuntimeException ignored) {
                // The storage provider may omit the display name.
            }
            draftFileName = filename;
            draftFilename.setText(filename);
        }
        if (request == SAVE_FILE && exportPath != null) {
            String destination = exportPath;
            run(() -> {
                byte[] bytes = api.download(destination);
                try (OutputStream output = getContentResolver().openOutputStream(uri, "wt")) {
                    if (output == null) throw new Api.ApiException("Не удалось открыть место сохранения.");
                    output.write(bytes);
                }
                return "Файл сохранён.";
            }, this::notifyUser);
        }
    }

    private static String statusLabel(JSONObject doc) {
        switch (doc.optString("status")) {
            case "signed": return "Подписан";
            case "cancelled": return "Отозван";
            case "expired": return "Ссылка истекла";
            case "pending": return "Ожидает подписи";
            default: return "Черновик";
        }
    }

    private static int statusColor(JSONObject doc) {
        if ("signed".equals(doc.optString("status"))) return 0xff126347;
        if ("expired".equals(doc.optString("status"))) return RED;
        if ("pending".equals(doc.optString("status"))) return 0xff865414;
        return MUTED;
    }

    private static String date(long millis) {
        return DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, new Locale("ru", "RU"))
                .format(new Date(millis));
    }

    private void hideKeyboard() {
        View focused = getCurrentFocus();
        if (focused != null) getSystemService(InputMethodManager.class).hideSoftInputFromWindow(focused.getWindowToken(), 0);
    }

    private void notifyUser(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private static String errorMessage(Exception error) {
        return error instanceof Api.ApiException ? error.getMessage() : "Не удалось выполнить запрос. Проверьте подключение и повторите.";
    }

    private interface Task<T> { T execute() throws Exception; }
    private interface Result<T> { void accept(T value); }

    private <T> void run(Task<T> task, Result<T> success) {
        if (busy) return;
        requestGeneration++;
        setBusy(true);
        worker.execute(() -> {
            try {
                T result = task.execute();
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    setBusy(false);
                    success.accept(result);
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    setBusy(false);
                    if (api != null && error instanceof Api.ApiException && ((Api.ApiException) error).status == 401) {
                        resetSession();
                    }
                    notifyUser(errorMessage(error));
                });
            }
        });
    }

    private void setBusy(boolean value) {
        busy = value;
        main.removeCallbacks(showProgress);
        if (value) main.postDelayed(showProgress, 140);
        else activityIndicator.setVisibility(View.INVISIBLE);
    }

    @Override public void onBackPressed() {
        if (busy) return;
        if ("pdf".equals(screen)) closePdf();
        else if ("codes".equals(screen)) loadTeam();
        else if ("new".equals(screen) || "details".equals(screen)) returnToDocuments();
        else if (api != null && !"dashboard".equals(screen)) openDocuments();
        else super.onBackPressed();
    }
}
