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
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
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

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ArrayList<JSONObject> documents = new ArrayList<>();
    private final ArrayList<JSONObject> clients = new ArrayList<>();
    private Credentials credentials;
    private Api api;
    private String accountPhone;
    private String role;
    private LinearLayout page;
    private ScrollView pageScroll;
    private View activityIndicator;
    private String screen, mode, next, draftId, exportPath;
    private String query = "", filter = "all", nextClient;
    private JSONObject counts, clientFilter, team;
    private JSONObject selected;
    private byte[] previewPdf;
    private Uri draftPdf;
    private String draftFileName;
    private EditText draftTitle, draftRecipient, draftPhone;
    private TextView draftFilename;
    private CheckBox draftIdentity;
    private DeliveryControls draftDelivery;
    private boolean busy;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        credentials = new Credentials(this);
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
            return new Api(null).json("/api/auth/account", new JSONObject().put("phone", number));
        }, result -> {
            if (result.has("token")) enter(result);
            else showAuth(result.optBoolean("registered"));
        });
    }

    private void showAuth(boolean registered) {
        layout("login", false);
        LinearLayout welcome = gradientCard();
        append(page, welcome, 3);
        gradientHeading(welcome, registered ? "Вход" : "Присоединиться к команде", registered ? "profile" : "team", 29);
        append(welcome, text("Номер SIM · " + accountPhone, 14, 0xfff0eaff, false), 8);
        LinearLayout box = card(SURFACE, BORDER, 17);
        append(page, box, 13);
        EditText code = registered ? null : field(box, "Код администратора", "Код из приглашения",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, 32);
        EditText name = registered ? null : field(box, "ФИО", "Фамилия, имя, отчество",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS, 120);
        EditText email = registered ? null : field(box, "Электронная почта", "name@example.ru",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, 254);
        int passwordType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        EditText password = field(box, registered ? "Пароль" : "Придумайте пароль",
                registered ? "Введите пароль" : "От 8 символов", passwordType, 128);
        EditText repeated = registered ? null : field(box, "Подтвердите пароль", "Повторите пароль", passwordType, 128);
        CheckBox showPassword = new CheckBox(this);
        showPassword.setText("Показать пароль");
        showPassword.setOnCheckedChangeListener((view, checked) -> {
            showPassword(password, checked);
            if (repeated != null) showPassword(repeated, checked);
        });
        append(box, showPassword, 8);
        CheckBox remember = new CheckBox(this);
        remember.setText("Запомнить вход");
        append(box, remember, 0);
        append(box, button(registered ? "Войти" : "Активировать доступ", true, () -> {
            String secret = password.getText().toString();
            String confirmation = registered ? "" : repeated.getText().toString();
            String address = registered ? "" : email.getText().toString().trim();
            String invite = registered ? "" : code.getText().toString().trim();
            String fullName = registered ? "" : name.getText().toString().trim();
            boolean persist = remember.isChecked();
            if (secret.length() < 8 || (!registered && (!secret.equals(confirmation) || address.isEmpty() || invite.isEmpty() || fullName.isEmpty()))) {
                notifyUser("Проверьте пароль и заполненные поля.");
                return;
            }
            hideKeyboard();
            run(() -> {
                JSONObject request = new JSONObject().put("phone", accountPhone).put("password", secret).put("remember", persist);
                if (!registered) request.put("confirmation", confirmation).put("email", address)
                        .put("code", invite).put("fullName", fullName);
                JSONObject session = new Api(null).json(registered ? "/api/auth/login" : "/api/auth/register", request);
                credentials.clear();
                if (persist) {
                    try {
                        credentials.save(accountPhone, session.getString("token"));
                    } catch (Exception error) {
                        session.put("rememberFailed", true);
                    }
                }
                return session;
            }, this::enter);
        }), 12);
    }

    private void showPassword(EditText field, boolean show) {
        int cursor = field.getSelectionEnd();
        field.setTransformationMethod(show ? null : android.text.method.PasswordTransformationMethod.getInstance());
        if (cursor >= 0) field.setSelection(Math.min(cursor, field.length()));
    }

    private void enter(JSONObject session) {
        api = new Api(session.optString("token"));
        role = session.optString("role");
        clearWorkspace();
        mode = null;
        showDashboard();
        if (session.optBoolean("rememberFailed")) notifyUser("Сеанс не удалось запомнить на этом устройстве.");
        refresh(null);
    }

    private void logout() {
        run(() -> api.json("/api/session/logout", new JSONObject()), result -> resetSession());
    }

    private void resetSession() {
        credentials.clear();
        api = null;
        role = null;
        clearWorkspace();
        showAuth(true);
    }

    private void clearWorkspace() {
        documents.clear();
        clients.clear();
        selected = clientFilter = counts = team = null;
        next = nextClient = null;
        previewPdf = null;
        query = "";
        filter = "all";
    }

    @Override protected void onDestroy() {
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
        card.setBackground(shape(color, 19, border));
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
        screen = screenName;
        LinearLayout root = vertical();
        root.setBackgroundColor(BG);
        LinearLayout bar = row();
        bar.setPadding(dp(18), dp(9), dp(18), dp(8));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.brand);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logo.setBackground(shape(Color.WHITE, 13, 0));
        logo.setClipToOutline(true);
        bar.addView(logo, new LinearLayout.LayoutParams(dp(39), dp(39)));
        TextView brand = text("Kvartal Group ЭДО", 16, INK, true);
        LinearLayout.LayoutParams weight = new LinearLayout.LayoutParams(0, -2, 1);
        weight.leftMargin = dp(10);
        bar.addView(brand, weight);
        append(root, bar, 0);
        TextView progress = text("Выполняем запрос…", 12, ACCENT, false);
        progress.setPadding(dp(18), dp(3), dp(18), dp(7));
        progress.setVisibility(busy ? View.VISIBLE : View.GONE);
        append(root, progress, 0);
        activityIndicator = progress;
        ScrollView scroll = new ScrollView(this);
        pageScroll = scroll;
        scroll.setFillViewport(true);
        page = vertical();
        page.setPadding(dp(18), dp(8), dp(18), dp(24));
        page.setFocusableInTouchMode(true);
        scroll.addView(page, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        if (navigation) addNavigation(root, screenName);
        setContentView(root);
        page.requestFocus();
    }

    private void addNavigation(LinearLayout root, String active) {
        View line = new View(this);
        line.setBackgroundColor(BORDER);
        root.addView(line, new LinearLayout.LayoutParams(-1, dp(1)));
        LinearLayout units = row();
        units.setBackgroundColor(SURFACE);
        units.setPadding(dp(8), dp(6), dp(8), dp(7));
        addTab(units, "Документы", "dashboard", active, this::openDocuments);
        addTab(units, "Клиенты", "clients", active, () -> loadClients(null));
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
        clickable(tab, selected ? LIGHT_ACCENT : SURFACE, 13, 0);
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
        if (clientFilter != null) append(page, button("← Клиенты", false, () -> loadClients(null)), 0);
        LinearLayout intro = gradientCard();
        append(page, intro, clientFilter == null ? 1 : 12);
        gradientHeading(intro, clientFilter == null ? "Документы" : clientFilter.optString("recipient"), "signing", 29);
        String description = clientFilter == null
                ? ("demo".equals(mode) ? "Тестовый контур в локальной сети" : "Отправка и контроль подписей")
                : clientFilter.optString("phone");
        append(intro, text(description, 13, 0xfff0eaff, false), 8);
        Button create = button("＋  Новый документ", false, this::showNew);
        create.setTextColor(ACCENT);
        clickable(create, Color.WHITE, 13, 0);
        append(intro, create, 15);
        addSearch();
        addFilters();
        LinearLayout heading = row();
        heading.addView(text("Журнал", 21, INK, true), new LinearLayout.LayoutParams(0, -2, 1));
        heading.addView(button("Обновить", false, () -> refresh(null)));
        append(page, heading, 10);
        if (documents.isEmpty()) {
            boolean initial = "all".equals(filter) && query.isEmpty();
            emptyState("dashboard", initial ? "Пока нет документов" : "Документы не найдены",
                    initial ? "Загрузите PDF, чтобы отправить его клиенту на подпись." : "Измените запрос или выберите другой статус.");
        }
        for (JSONObject doc : documents) {
            LinearLayout item = card(SURFACE, BORDER, 15);
            clickable(item, SURFACE, 19, BORDER);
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
            append(page, item, 9);
        }
        if (next != null) append(page, button("Загрузить ещё", false, () -> refresh(next)), 12);
    }

    private void addSearch() {
        LinearLayout box = row();
        EditText search = new EditText(this);
        search.setSingleLine(true);
        search.setHint("Название, клиент или телефон");
        search.setContentDescription("Поиск документов");
        search.setText(query);
        search.setTextSize(14);
        search.setTextColor(INK);
        search.setHintTextColor(MUTED);
        search.setBackground(shape(SURFACE, 13, BORDER));
        search.setPadding(dp(12), 0, dp(10), 0);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        box.addView(search, new LinearLayout.LayoutParams(0, dp(48), 1));
        Runnable apply = () -> {
            query = search.getText().toString().trim();
            hideKeyboard();
            refresh(null);
        };
        search.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH || busy) return false;
            apply.run();
            return true;
        });
        LinearLayout.LayoutParams margin = new LinearLayout.LayoutParams(-2, -2);
        margin.leftMargin = dp(7);
        box.addView(button(query.isEmpty() ? "Найти" : "Сбросить", false, () -> {
            if (!query.isEmpty() && query.equals(search.getText().toString().trim())) search.setText("");
            apply.run();
        }), margin);
        append(page, box, 13);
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
                refresh(null);
            });
            chip.setMinimumHeight(dp(43));
            chip.setMinHeight(dp(43));
            if (!selected) clickable(chip, SURFACE, 12, BORDER);
            chip.setSelected(selected);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
            params.rightMargin = dp(6);
            strips.addView(chip, params);
        }
        View active = strips.getChildAt(selectedIndex);
        scroll.post(() -> scroll.scrollTo(Math.max(0, active.getRight() - scroll.getWidth()), 0));
        append(page, scroll, 10);
    }

    private void emptyState(String icon, String title, String hint) {
        LinearLayout empty = card(SURFACE, BORDER, 16);
        EdoIcon symbol = new EdoIcon(this, icon, ACCENT);
        symbol.setBackground(shape(LIGHT_ACCENT, 13, 0));
        symbol.setPadding(dp(10), dp(10), dp(10), dp(10));
        empty.addView(symbol, new LinearLayout.LayoutParams(dp(43), dp(43)));
        append(empty, text(title, 17, INK, true), 11);
        append(empty, text(hint, 14, MUTED, false), 6);
        append(page, empty, 9);
    }

    private TextView statusBadge(JSONObject doc) {
        int color = statusColor(doc);
        TextView label = text(statusLabel(doc), 11, color, true);
        label.setBackground(shape(Color.argb(18, Color.red(color), Color.green(color), Color.blue(color)), 10, 0));
        label.setPadding(dp(8), dp(6), dp(8), dp(6));
        return label;
    }

    private void createStaffCode() {
        run(() -> api.json("/api/staff/invite", new JSONObject()), result -> {
            String code = result.optString("code");
            new AlertDialog.Builder(this).setTitle("Код для сотрудника")
                    .setMessage(code + "\n\nКод действует сутки. Использовать его можно один раз.")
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
        clientFilter = null;
        query = "";
        filter = "all";
        documents.clear();
        counts = null;
        next = null;
        showDashboard();
        refresh(null);
    }

    private void refresh(String cursor) {
        Uri.Builder request = new Uri.Builder().path("/api/documents")
                .appendQueryParameter("status", filter).appendQueryParameter("q", query);
        if (cursor != null) request.appendQueryParameter("before", cursor);
        if (clientFilter != null) request.appendQueryParameter("phone", clientFilter.optString("phone"));
        int scroll = cursor == null ? 0 : pageScroll.getScrollY();
        run(() -> api.json(request.build().toString(), null), list -> {
            setList(list, cursor != null);
            showDashboard();
            if (scroll > 0) pageScroll.post(() -> pageScroll.scrollTo(0, scroll));
        });
    }

    private void setList(JSONObject list, boolean append) {
        if (!append) documents.clear();
        mode = list.optString("mode");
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

    private void loadClients(String cursor) {
        int scroll = cursor == null ? 0 : pageScroll.getScrollY();
        if (!"clients".equals(screen)) showClients();
        run(() -> api.json("/api/clients" + (cursor == null ? "" : "?before=" + cursor), null), result -> {
            if (cursor == null) clients.clear();
            readItems(clients, result.optJSONArray("clients"));
            nextClient = result.isNull("next") ? null : result.optString("next", null);
            showClients();
            if (scroll > 0) pageScroll.post(() -> pageScroll.scrollTo(0, scroll));
        });
    }

    private void showClients() {
        layout("clients", true);
        append(page, text("Клиенты", 28, INK, true), 0);
        append(page, button("Обновить", false, () -> loadClients(null)), 14);
        if (clients.isEmpty()) emptyState("clients", "Пока нет клиентов",
                "Клиент появится здесь после сохранения первого документа.");
        for (JSONObject client : clients) {
            LinearLayout item = card(SURFACE, BORDER, 15);
            clickable(item, SURFACE, 19, BORDER);
            item.setOnClickListener(view -> {
                if (busy) return;
                clientFilter = client;
                query = "";
                filter = "all";
                documents.clear();
                counts = null;
                next = null;
                showDashboard();
                refresh(null);
            });
            append(item, text(client.optString("recipient"), 17, INK, true), 0);
            append(item, text(client.optString("phone"), 14, MUTED, false), 8);
            append(item, text("Документов · " + client.optInt("documents"), 12, ACCENT, true), 8);
            append(page, item, 10);
        }
        if (nextClient != null) append(page, button("Загрузить ещё", false, () -> loadClients(nextClient)), 12);
    }

    private void loadTeam() {
        if (!"team".equals(screen)) showTeam();
        run(() -> api.json("/api/staff", null), result -> {
            team = result;
            showTeam();
        });
    }

    private void showTeam() {
        layout("team", true);
        append(page, text("Команда", 28, INK, true), 0);
        LinearLayout invite = card(SURFACE, BORDER, 16);
        append(page, invite, 14);
        append(invite, text("Приглашения", 19, INK, true), 0);
        if (team != null) append(invite, text("Действующих кодов · " + team.optInt("activeInvitations"), 14, MUTED, false), 8);
        append(invite, button("Создать код для сотрудника", true, this::createStaffCode), 14);
        append(invite, button("Действующие коды", false, this::loadInvitationCodes), 8);
        append(page, button("Обновить команду", false, this::loadTeam), 10);
        JSONArray members = team == null ? null : team.optJSONArray("members");
        for (int i = 0; members != null && i < members.length(); i++) {
            JSONObject member = members.optJSONObject(i);
            LinearLayout item = card(SURFACE, BORDER, 15);
            append(item, text(roleLabel(member.optString("role")), 13, ACCENT, true), 0);
            if (!member.isNull("fullName")) append(item, text(member.optString("fullName"), 17, INK, true), 7);
            append(item, text(member.optString("phone"), 17, INK, true), 7);
            if (!member.isNull("email")) append(item, text(member.optString("email"), 14, MUTED, false), 6);
            append(page, item, 10);
        }
    }

    private void loadInvitationCodes() {
        run(() -> api.json("/api/staff/invitations", null), result -> showInvitationCodes(result.optJSONArray("codes")));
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
        append(account, text(accountPhone, 20, INK, true), 8);
        try {
            String version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            append(account, text("Версия " + version, 13, MUTED, false), 12);
        } catch (PackageManager.NameNotFoundException ignored) {
            // The package manager can omit metadata for a package being replaced.
        }
        if ("demo".equals(mode)) append(page, banner("Локальная тестовая сеть"), 12);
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
        if (clientFilter != null) {
            String phone = clientFilter.optString("phone");
            String name = clientFilter.optString("recipient");
            if (!phone.equals(name)) draftRecipient.setText(name);
            draftPhone.setText(phone);
        }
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
        showDashboard();
        refresh(null);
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
            if ("preview".equals(delivery)) append(signing, text("Тестовое сообщение · без доставки", 13, MUTED, false), 8);
            if ("failed".equals(delivery)) append(signing, text("Приём провайдером не подтверждён", 13, RED, false), 8);
            append(signing, button("draft".equals(status) ? "Отправить на подпись" : "Отправить новый код",
                    true, () -> chooseDelivery(doc)), 10);
            if ("demo".equals(mode) && "pending".equals(status)) {
                append(signing, button("Открыть тестовое подписание", false, () -> run(
                        () -> api.json(path() + "/test-link", null),
                        result -> openTestLink(result.optString("link")))), 8);
            }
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
            JSONObject preview = doc.optJSONObject("preview");
            doc.remove("preview");
            openDetails(doc);
            if (preview == null) notifyUser("Провайдер принял сообщение для " + channelLabel(channel) + ".");
            else new AlertDialog.Builder(this).setTitle("Предпросмотр сообщения · " + channelLabel(channel))
                    .setMessage(preview.optString("text") + "\n\nКанал доставки ещё не подключён.")
                    .setNegativeButton("Закрыть", null)
                    .setPositiveButton("Открыть тестовое подписание", (dialog, which) -> openTestLink(preview.optString("link")))
                    .show();
        });
    }

    private void openTestLink(String link) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(link)));
        } catch (android.content.ActivityNotFoundException error) {
            notifyUser("На устройстве нет браузера для открытия ссылки.");
        }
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
        activityIndicator.setVisibility(value ? View.VISIBLE : View.GONE);
    }

    @Override public void onBackPressed() {
        if (busy) return;
        if ("pdf".equals(screen)) closePdf();
        else if ("codes".equals(screen)) loadTeam();
        else if ("new".equals(screen) || "details".equals(screen)) returnToDocuments();
        else if ("dashboard".equals(screen) && clientFilter != null) loadClients(null);
        else if (api != null && !"dashboard".equals(screen)) openDocuments();
        else super.onBackPressed();
    }
}
