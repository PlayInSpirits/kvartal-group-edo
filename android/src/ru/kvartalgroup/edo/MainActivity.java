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
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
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
    private static final int BG = 0xffeef3fa;
    private static final int SURFACE = Color.WHITE;
    private static final int INK = 0xff14243d;
    private static final int MUTED = 0xff4a5f7a;
    private static final int BLUE = 0xff1554b9;
    private static final int LIGHT_BLUE = 0xffe3edff;
    private static final int BORDER = 0xffd7e1ee;
    private static final int RED = 0xffa02837;
    private static final int PICK_PDF = 10;
    private static final int SAVE_FILE = 11;
    private static final int PERMISSION_SIM = 12;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ArrayList<JSONObject> documents = new ArrayList<>();
    private Credentials credentials;
    private Api api;
    private String accountPhone;
    private String role;
    private LinearLayout page;
    private View activityIndicator;
    private String screen, mode, next, draftId, exportPath;
    private JSONObject selected;
    private Uri draftPdf;
    private EditText draftTitle, draftRecipient, draftPhone;
    private TextView draftFilename;
    private CheckBox draftIdentity;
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
        LinearLayout box = card(SURFACE, BORDER, 17);
        append(page, box, 0);
        append(box, text(registered ? "Вход" : "Вход по приглашению", 26, INK, true), 0);
        append(box, text("Номер SIM · " + accountPhone, 14, MUTED, false), 10);
        int passwordType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
        EditText password = field(box, "Пароль", registered ? "Введите пароль" : "От 8 символов", passwordType, 128);
        EditText repeated = registered ? null : field(box, "Подтвердите пароль", "Повторите пароль", passwordType, 128);
        EditText email = registered ? null : field(box, "Электронная почта", "name@example.ru",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, 254);
        EditText code = registered ? null : field(box, "Код администратора", "Код из приглашения",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, 32);
        CheckBox remember = new CheckBox(this);
        remember.setText("Запомнить пароль");
        append(box, remember, 12);
        append(box, button(registered ? "Войти" : "Активировать доступ", true, () -> {
            String secret = password.getText().toString();
            String confirmation = registered ? "" : repeated.getText().toString();
            String address = registered ? "" : email.getText().toString().trim();
            String invite = registered ? "" : code.getText().toString().trim();
            boolean persist = remember.isChecked();
            if (secret.length() < 8 || (!registered && (!secret.equals(confirmation) || address.isEmpty() || invite.isEmpty()))) {
                notifyUser("Проверьте пароль и заполненные поля.");
                return;
            }
            hideKeyboard();
            run(() -> {
                JSONObject request = new JSONObject().put("phone", accountPhone).put("password", secret).put("remember", persist);
                if (!registered) request.put("confirmation", confirmation).put("email", address).put("code", invite);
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

    private void enter(JSONObject session) {
        api = new Api(session.optString("token"));
        role = session.optString("role");
        documents.clear();
        selected = null;
        next = null;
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
        documents.clear();
        selected = null;
        showAuth(true);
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
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x280f498b), shape(color, radius, border), null));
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

    private Button button(String title, boolean primary, Runnable action) {
        Button button = new Button(this);
        button.setText(title);
        button.setAllCaps(false);
        button.setTextSize(14);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setTextColor(primary ? Color.WHITE : BLUE);
        button.setMinHeight(dp(49));
        button.setMinimumHeight(dp(49));
        button.setPadding(dp(10), dp(10), dp(10), dp(10));
        button.setStateListAnimator(null);
        clickable(button, primary ? BLUE : LIGHT_BLUE, 13, 0);
        button.setOnClickListener(view -> {
            if (!busy) action.run();
        });
        return button;
    }

    private void layout(String screenName, boolean showSettingsAction) {
        screen = screenName;
        LinearLayout root = vertical();
        root.setBackgroundColor(BG);
        LinearLayout bar = row();
        bar.setPadding(dp(18), dp(10), dp(18), dp(9));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.brand);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logo.setBackground(shape(Color.WHITE, 13, 0));
        logo.setClipToOutline(true);
        bar.addView(logo, new LinearLayout.LayoutParams(dp(45), dp(45)));
        TextView brand = text("Kvartal Group ЭДО", 17, INK, true);
        LinearLayout.LayoutParams weight = new LinearLayout.LayoutParams(0, -2, 1);
        weight.leftMargin = dp(10);
        bar.addView(brand, weight);
        if (showSettingsAction) bar.addView(button("Выйти", false, this::logout));
        append(root, bar, 0);
        TextView progress = text("Выполняем запрос…", 12, BLUE, false);
        progress.setPadding(dp(18), dp(3), dp(18), dp(7));
        progress.setVisibility(busy ? View.VISIBLE : View.GONE);
        append(root, progress, 0);
        activityIndicator = progress;
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        page = vertical();
        page.setPadding(dp(18), dp(8), dp(18), dp(24));
        page.setFocusableInTouchMode(true);
        scroll.addView(page, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        page.requestFocus();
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
        }
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(max)});
        field.setTextSize(15);
        field.setTextColor(INK);
        field.setHintTextColor(MUTED);
        field.setBackground(shape(0xfff5f8fd, 11, BORDER));
        field.setPadding(dp(12), dp(12), dp(12), dp(12));
        field.setMinHeight(dp(48));
        append(box, field, 6);
        return field;
    }

    private void showDashboard() {
        layout("dashboard", true);
        if ("demo".equals(mode)) append(page, banner("Локальная сеть · используйте только тестовые документы"), 0);
        LinearLayout intro = card(0xff172f57, 0, 18);
        append(page, intro, "demo".equals(mode) ? 13 : 0);
        append(intro, text("Документы", 31, Color.WHITE, true), 0);
        append(intro, text("Отправка и проверка подписей", 14, 0xffd0dff5, false), 7);
        append(intro, button("Новый документ", false, this::showNew), 17);
        if ("admin".equals(role)) append(page, button("Создать код для сотрудника", false, this::createStaffCode), 12);

        LinearLayout heading = row();
        TextView listTitle = text("История", 21, INK, true);
        heading.addView(listTitle, new LinearLayout.LayoutParams(0, -2, 1));
        heading.addView(button("Обновить", false, () -> refresh(null)));
        append(page, heading, 15);

        if (documents.isEmpty()) {
            LinearLayout empty = card(SURFACE, BORDER, 16);
            append(empty, text("Здесь появятся ваши документы", 15, MUTED, false), 0);
            append(page, empty, 9);
        }
        for (JSONObject doc : documents) {
            LinearLayout item = card(SURFACE, BORDER, 15);
            clickable(item, SURFACE, 19, BORDER);
            item.setFocusable(true);
            item.setOnClickListener(view -> {
                if (!busy) openDetails(doc);
            });
            append(item, text(statusLabel(doc), 12, statusColor(doc), true), 0);
            append(item, text(doc.optString("title"), 18, INK, true), 7);
            append(item, text(doc.optString("recipient") + "  ·  " + date(doc.optLong("created")), 13, MUTED, false), 7);
            append(page, item, 9);
        }
        if (next != null) append(page, button("Загрузить ещё", false, () -> refresh(next)), 12);
    }

    private void createStaffCode() {
        run(() -> api.json("/api/staff/invite", new JSONObject()), result -> {
            String code = result.optString("code");
            new AlertDialog.Builder(this).setTitle("Код для сотрудника")
                    .setMessage(code + "\n\nКод действует сутки. Использовать его можно один раз.")
                    .setNegativeButton("Закрыть", null)
                    .setPositiveButton("Скопировать", (dialog, which) -> {
                        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
                        ClipData clip = ClipData.newPlainText("Код для сотрудника", code);
                        android.os.PersistableBundle extras = new android.os.PersistableBundle();
                        extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
                        clip.getDescription().setExtras(extras);
                        clipboard.setPrimaryClip(clip);
                    }).show();
        });
    }

    private TextView banner(String value) {
        TextView banner = text(value, 12, 0xff214d86, true);
        banner.setBackground(shape(LIGHT_BLUE, 11, 0));
        banner.setPadding(dp(11), dp(10), dp(11), dp(10));
        return banner;
    }

    private void refresh(String cursor) {
        run(() -> api.json("/api/documents" + (cursor == null ? "" : "?before=" + cursor), null), list -> {
            setList(list, cursor != null);
            showDashboard();
        });
    }

    private void setList(JSONObject list, boolean append) {
        if (!append) documents.clear();
        mode = list.optString("mode");
        next = list.isNull("next") ? null : list.optString("next", null);
        JSONArray items = list.optJSONArray("documents");
        for (int index = 0; items != null && index < items.length(); index++) {
            JSONObject item = items.optJSONObject(index);
            if (item != null) documents.add(item);
        }
    }

    private void showNew() {
        layout("new", false);
        draftPdf = null;
        draftId = null;
        append(page, button("К документам", false, this::showDashboard), 0);
        LinearLayout form = card(SURFACE, BORDER, 17);
        append(page, form, 14);
        append(form, text("Новый документ", 27, INK, true), 0);
        append(form, text("Отправьте ссылку и код клиенту через мессенджер.", 14, MUTED, false), 8);
        draftTitle = field(form, "Название документа", "Например, акт приёма-передачи",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, 120);
        draftRecipient = field(form, "ФИО клиента", "Фамилия, имя, отчество",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS, 120);
        draftPhone = field(form, "Телефон клиента", "+7 900 000-00-00", InputType.TYPE_CLASS_PHONE, 25);
        draftIdentity = new CheckBox(this);
        draftIdentity.setText("Я установил личность клиента и проверил, что этот номер принадлежит ему.");
        append(form, draftIdentity, 12);
        append(form, button("Выбрать PDF", false, () -> {
            hideKeyboard();
            Intent request = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/pdf");
            request.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(request, PICK_PDF);
        }), 17);
        draftFilename = text("PDF до 10 МиБ", 13, MUTED, false);
        append(form, draftFilename, 7);
        append(form, button("Отправить на подпись", true, this::submitDocument), 17);
    }

    private void submitDocument() {
        String title = draftTitle.getText().toString().trim();
        String recipient = draftRecipient.getText().toString().trim();
        String phone = draftPhone.getText().toString().trim();
        if (title.isEmpty() || recipient.isEmpty() || !phone.replaceAll("[ ()-]", "").matches("(?:\\+?7|8)\\d{10}")) {
            notifyUser("Заполните название, ФИО и телефон в формате +7.");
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
        run(() -> {
            InputStream input = getContentResolver().openInputStream(source);
            if (input == null) throw new Api.ApiException("Не удалось прочитать выбранный PDF.");
            byte[] bytes = Api.read(input, Api.MAX_PDF);
            JSONObject payload = new JSONObject()
                    .put("id", id).put("title", title).put("recipient", recipient).put("phone", phone)
                    .put("identityConfirmed", true)
                    .put("pdf", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP));
            return api.json("/api/documents", payload);
        }, doc -> {
            openDetails(doc);
            sendInvitation();
        });
    }

    private void openDetails(JSONObject doc) {
        selected = doc;
        documents.removeIf(item -> item.optString("id").equals(doc.optString("id")));
        int index = 0;
        while (index < documents.size() && documents.get(index).optLong("created") > doc.optLong("created")) index++;
        documents.add(index, doc);
        showDetails();
    }

    private void showDetails() {
        layout("details", false);
        append(page, button("К документам", false, this::showDashboard), 0);
        JSONObject doc = selected;
        String status = doc.optString("status");
        LinearLayout box = card(SURFACE, BORDER, 17);
        append(page, box, 14);
        append(box, text(statusLabel(doc), 13, statusColor(doc), true), 0);
        append(box, text(doc.optString("title"), 27, INK, true), 7);
        append(box, text(doc.optString("recipient") + "\n" + doc.optString("phone"), 15, MUTED, false), 10);
        append(box, text("Создан " + date(doc.optLong("created")), 13, MUTED, false), 12);
        if ("pending".equals(status)) {
            append(box, text("Ссылка действует до " + date(doc.optLong("expires")), 13, MUTED, false), 6);
        }
        if ("signed".equals(status)) {
            append(box, text("Подписано " + date(doc.optLong("signed")), 13, MUTED, false), 6);
        }
        append(page, button("Сохранить PDF", true, () -> export("pdf", "application/pdf", safeTitle(doc) + ".pdf")), 14);
        if ("signed".equals(status)) {
            append(page, button("Сохранить протокол подписи", false,
                    () -> export("evidence", "application/json", safeTitle(doc) + "-подпись.json")), 8);
        }
        if ("pending".equals(status) || "draft".equals(status) || "expired".equals(status)) {
            append(page, button("draft".equals(status) ? "Поделиться ссылкой и кодом" : "Выпустить новую ссылку и код",
                    true, this::sendInvitation), 8);
            append(page, button("Отозвать ссылку", false, () -> new AlertDialog.Builder(this)
                    .setTitle("Отозвать ссылку?")
                    .setMessage("Клиент потеряет доступ к подписанию.")
                    .setNegativeButton("Назад", null)
                    .setPositiveButton("Отозвать", (dialog, which) ->
                            run(() -> api.json(path() + "/cancel", new JSONObject()), this::openDetails))
                    .show()), 8);
        }
        append(page, button("Обновить статус", false,
                () -> run(() -> api.json(path(), null), this::openDetails)), 8);
    }

    private void sendInvitation() {
        String target = path();
        run(() -> api.json(target + "/invite", new JSONObject()), doc -> {
            String link = doc.optString("link");
            String code = doc.optString("code");
            doc.remove("link");
            doc.remove("code");
            openDetails(doc);
            String message = "Kvartal Group ЭДО\nДокумент на подпись: " + doc.optString("title")
                    + "\nСсылка действует 1 час: " + link + "\nКод подписи: " + code;
            Intent share = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, message);
            startActivity(Intent.createChooser(share, "Выберите мессенджер и чат клиента"));
        });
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
            String filename = "PDF выбран";
            try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) filename = cursor.getString(0);
            } catch (RuntimeException ignored) {
                // The storage provider may omit the display name.
            }
            if (draftTitle.getText().length() == 0) {
                draftTitle.setText(filename.replaceFirst("(?i)\\.pdf$", ""));
            }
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
            default: return "Готов к отправке";
        }
    }

    private static int statusColor(JSONObject doc) {
        if ("signed".equals(doc.optString("status"))) return 0xff126347;
        if ("expired".equals(doc.optString("status"))) return RED;
        return BLUE;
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
        if (api != null && !"dashboard".equals(screen)) showDashboard();
        else super.onBackPressed();
    }
}
