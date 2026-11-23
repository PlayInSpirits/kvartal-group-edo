package ru.kvartalgroup.edo;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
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
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.io.OutputStream;
import java.text.DateFormat;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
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

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ArrayList<JSONObject> documents = new ArrayList<>();
    private Credentials credentials;
    private LocalStore local;
    private boolean localMode;
    private Api api;
    private LinearLayout page;
    private View activityIndicator;
    private String screen, mode, next, draftId, exportPath;
    private JSONObject selected;
    private Uri draftPdf;
    private EditText draftTitle, draftRecipient, draftPhone;
    private TextView draftFilename;
    private Api.SigningLink signingLink;
    private JSONObject signingInfo;
    private byte[] signingPdf;
    private boolean signingPdfOpened, signingConsent, signingZoom;
    private long requestAgainAt;
    private boolean busy;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        credentials = new Credentials(this);
        local = new LocalStore(this);
        try {
            String token = credentials.token();
            if (!token.isEmpty()) api = new Api(credentials.address(), token);
        } catch (Exception ignored) {
            // A reset Android Keystore requires re-entering the token.
        }
        String invitation = invitationFrom(getIntent());
        if (invitation != null) {
            showSigningEntry(invitation);
            openSigningLink(invitation);
        } else {
            openLocal();
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String invitation = invitationFrom(intent);
        if (invitation == null || busy) return;
        setIntent(intent);
        showSigningEntry(invitation);
        openSigningLink(invitation);
    }

    private String invitationFrom(Intent intent) {
        Uri uri = intent.getData();
        if (!Intent.ACTION_VIEW.equals(intent.getAction()) || uri == null
                || !"kvartal-edo".equals(uri.getScheme()) || !"sign".equals(uri.getHost())) return null;
        return uri.getQueryParameter("url");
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
        if (showSettingsAction) bar.addView(button("Настройки", false, this::showSettings));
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

    private void openLocal() {
        localMode = true;
        documents.clear();
        selected = null;
        mode = "local";
        next = null;
        showDashboard();
        refresh(null);
    }

    private void showSettings() {
        layout("settings", false);
        append(page, button("Локальные документы", false, this::openLocal), 0);
        LinearLayout box = card(SURFACE, BORDER, 17);
        append(page, box, api == null ? 0 : 14);
        append(box, text("Подключение к ЭДО", 27, INK, true), 0);
        append(box, text("Введите адрес и ключ доступа, которые выдал администратор.", 14, MUTED, false), 8);
        EditText address = field(box, "Адрес сервера", "https://edo.example.ru",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, 300);
        address.setText(credentials.address());
        EditText token = field(box, "Ключ доступа", "Ключ администратора",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 256);
        try {
            token.setText(credentials.token());
        } catch (Exception ignored) {
            // Leave the field available for a new token.
        }
        append(box, button("Подключиться", true, () -> {
            Api candidate;
            String key = token.getText().toString().trim();
            try {
                candidate = new Api(address.getText().toString(), key);
            } catch (IllegalArgumentException error) {
                notifyUser(error.getMessage());
                return;
            }
            hideKeyboard();
            run(() -> {
                JSONObject list = candidate.json("/api/documents", null);
                credentials.save(candidate.base, key);
                return list;
            }, result -> {
                api = candidate;
                localMode = false;
                setList(result, false);
                showDashboard();
            });
        }), 18);
        append(page, button("Подписать по ссылке", false, () -> showSigningEntry("")), 14);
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
        if (localMode) append(page, banner("Локальный режим · документы на этом телефоне"), 0);
        else if ("demo".equals(mode)) append(page, banner("Демо · СМС сохраняются на тестовом сервере"), 0);
        LinearLayout intro = card(0xff172f57, 0, 18);
        append(page, intro, localMode || "demo".equals(mode) ? 13 : 0);
        append(intro, text("Документы", 31, Color.WHITE, true), 0);
        append(intro, text("Отправка и проверка подписей", 14, 0xffd0dff5, false), 7);
        append(intro, button("Новый документ", false, this::showNew), 17);
        if (!localMode) append(page, button("Подписать по ссылке", false, () -> showSigningEntry("")), 10);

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

    private TextView banner(String value) {
        TextView banner = text(value, 12, 0xff214d86, true);
        banner.setBackground(shape(LIGHT_BLUE, 11, 0));
        banner.setPadding(dp(11), dp(10), dp(11), dp(10));
        return banner;
    }

    private void refresh(String cursor) {
        run(() -> localMode ? local.list()
                : api.json("/api/documents" + (cursor == null ? "" : "?before=" + cursor), null), list -> {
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
        append(form, text(localMode ? "PDF сохранится на этом телефоне."
                : "Клиент получит СМС со ссылкой на PDF.", 14, MUTED, false), 8);
        draftTitle = field(form, "Название документа", "Например, акт приёма-передачи",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, 120);
        draftRecipient = field(form, "ФИО клиента", "Фамилия, имя, отчество",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS, 120);
        draftPhone = field(form, "Телефон клиента", "+7 900 000-00-00", InputType.TYPE_CLASS_PHONE, 25);
        append(form, button("Выбрать PDF", false, () -> {
            hideKeyboard();
            Intent request = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/pdf");
            request.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(request, PICK_PDF);
        }), 17);
        draftFilename = text("PDF до 10 МиБ", 13, MUTED, false);
        append(form, draftFilename, 7);
        append(form, button(localMode ? "Сохранить документ" : "Отправить на подпись", true, this::submitDocument), 17);
    }

    private void showSigningEntry(String initial) {
        layout("sign-entry", false);
        signingLink = null;
        signingInfo = null;
        signingPdf = null;
        signingPdfOpened = false;
        signingConsent = false;
        signingZoom = false;
        requestAgainAt = 0;
        append(page, button("Назад", false, this::goHome), 0);
        LinearLayout box = card(SURFACE, BORDER, 17);
        append(page, box, 14);
        append(box, text("Подписать документ", 27, INK, true), 0);
        EditText address = field(box, "Ссылка из СМС", "https://…",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, 512);
        address.setText(initial);
        append(box, button("Открыть документ", true, () -> openSigningLink(address.getText().toString())), 17);
    }

    private void openSigningLink(String value) {
        Api.SigningLink link;
        try {
            link = new Api.SigningLink(value);
        } catch (IllegalArgumentException error) {
            notifyUser(error.getMessage());
            return;
        }
        hideKeyboard();
        run(() -> link.json("info", null), result -> {
            signingLink = link;
            signingInfo = result;
            showSigningDocument();
        });
    }

    private void showSigningDocument() {
        layout("sign-document", false);
        append(page, button("Назад", false, () -> showSigningEntry(signingLink.api.base + signingLink.path)), 0);
        if (signingInfo.optBoolean("demo")) append(page, banner("Демо · СМС сохраняются на тестовом сервере"), 12);
        LinearLayout doc = card(SURFACE, BORDER, 17);
        append(page, doc, 14);
        boolean signed = !signingInfo.isNull("signed");
        append(doc, text(signed ? "Подписано" : "Документ на подпись", 13,
                signed ? 0xff126347 : BLUE, true), 0);
        append(doc, text(signingInfo.optString("title"), 27, INK, true), 8);
        if (signed) {
            append(doc, text("Подтверждено " + date(signingInfo.optLong("signed")), 14, MUTED, false), 8);
        } else {
            append(doc, text("Код поступит на номер " + signingInfo.optString("phone") + ".", 14, MUTED, false), 8);
        }
        append(doc, button("Просмотреть PDF", false, () -> openSigningPdf(0)), 16);
        if (signed) return;

        LinearLayout box = card(SURFACE, BORDER, 17);
        append(page, box, 14);
        append(box, text("Подтверждение подписи", 20, INK, true), 0);
        append(box, button("Соглашение об использовании ПЭП", false, () ->
                new AlertDialog.Builder(this).setTitle("Соглашение об использовании ПЭП")
                        .setMessage(signingInfo.optString("agreement")).setPositiveButton("Закрыть", null).show()), 14);
        CheckBox consent = new CheckBox(this);
        consent.setText("Я ознакомился с документом и принимаю соглашение об использовании ПЭП.");
        consent.setTextColor(INK);
        consent.setTextSize(14);
        consent.setMinHeight(dp(49));
        consent.setChecked(signingConsent);
        consent.setEnabled(signingPdfOpened);
        append(box, consent, 12);
        if (!signingPdfOpened) append(box, text("Откройте PDF, чтобы продолжить.", 13, MUTED, false), 6);

        Button request = button("Получить код по СМС", false, this::requestSigningCode);
        append(box, request, 13);
        EditText code = field(box, "Шестизначный код", "Введите код из СМС",
                InputType.TYPE_CLASS_NUMBER, 6);
        Button sign = button("Подписать документ", true, () -> confirmSignature(code.getText().toString()));
        append(box, sign, 14);
        Runnable update = () -> {
            boolean available = signingPdfOpened && signingConsent;
            for (View control : new View[]{request, code, sign}) {
                control.setEnabled(available);
                control.setAlpha(available ? 1f : 0.62f);
            }
        };
        consent.setOnCheckedChangeListener((view, checked) -> {
            signingConsent = checked;
            update.run();
        });
        update.run();
    }

    private void openSigningPdf(int index) {
        run(() -> {
            byte[] bytes = signingPdf == null ? signingLink.pdf() : signingPdf;
            PdfPage result = PdfPage.render(getCacheDir(), bytes, index);
            signingPdf = bytes;
            return result;
        }, result -> {
            signingPdfOpened = true;
            showPdfPage(result);
        });
    }

    private void showPdfPage(PdfPage item) {
        layout("sign-pdf", false);
        append(page, button("К подписанию", false, this::showSigningDocument), 0);
        append(page, text("Страница " + (item.index + 1) + " из " + item.count, 15, INK, true), 13);
        append(page, button(signingZoom ? "Уменьшить" : "Увеличить", false, () -> {
            signingZoom = !signingZoom;
            showPdfPage(item);
        }), 8);
        ImageView image = new ImageView(this);
        image.setImageBitmap(item.image);
        image.setContentDescription("Страница PDF " + (item.index + 1));
        image.setAdjustViewBounds(true);
        if (signingZoom) {
            HorizontalScrollView horizontal = new HorizontalScrollView(this);
            horizontal.setFillViewport(true);
            horizontal.addView(image, new HorizontalScrollView.LayoutParams(item.image.getWidth(), -2));
            append(page, horizontal, 10);
        } else {
            append(page, image, 10);
        }
        if (item.index > 0) append(page, button("Предыдущая страница", false, () -> openSigningPdf(item.index - 1)), 8);
        if (item.index + 1 < item.count) append(page, button("Следующая страница", false, () -> openSigningPdf(item.index + 1)), 8);
    }

    private void requestSigningCode() {
        long remaining = (requestAgainAt - android.os.SystemClock.elapsedRealtime() + 999) / 1000;
        if (remaining > 0) {
            notifyUser("Запросите новый код через " + remaining + " с.");
            return;
        }
        run(() -> signingLink.json("code", new JSONObject()), result -> {
            requestAgainAt = android.os.SystemClock.elapsedRealtime() + 1000L * result.optInt("resendAfterSeconds", 60);
            notifyUser("Код отправлен. Он действует 5 минут.");
        });
    }

    private void confirmSignature(String code) {
        if (!code.matches("\\d{6}")) {
            notifyUser("Введите шестизначный код из СМС.");
            return;
        }
        hideKeyboard();
        run(() -> {
            JSONObject result = signingLink.json("sign", new JSONObject().put("code", code).put("consent", true));
            signingInfo.put("signed", Instant.parse(result.getString("signedAt")).toEpochMilli());
            return signingInfo;
        }, result -> showSigningDocument());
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
        hideKeyboard();
        if (draftId == null) draftId = UUID.randomUUID().toString();
        String id = draftId;
        Uri source = draftPdf;
        run(() -> {
            InputStream input = getContentResolver().openInputStream(source);
            if (input == null) throw new Api.ApiException("Не удалось прочитать выбранный PDF.");
            byte[] bytes = Api.read(input, Api.MAX_PDF);
            if (localMode) return local.create(id, title, recipient, phone, bytes);
            JSONObject payload = new JSONObject()
                    .put("id", id).put("title", title).put("recipient", recipient).put("phone", phone)
                    .put("pdf", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP));
            return api.json("/api/documents", payload);
        }, doc -> {
            openDetails(doc);
            if (!localMode) sendInvitation();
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
        if ("pending".equals(status) && !localMode) {
            append(box, text("Ссылка действует до " + date(doc.optLong("expires")), 13, MUTED, false), 6);
        }
        if ("signed".equals(status)) {
            append(box, text((localMode ? "Подтверждение внесено " : "Подписано ") + date(doc.optLong("signed")), 13, MUTED, false), 6);
        }
        append(page, button("Сохранить PDF", true, () -> export("pdf", "application/pdf", safeTitle(doc) + ".pdf")), 14);
        if ("signed".equals(status)) {
            append(page, button(localMode ? "Сохранить запись о подтверждении" : "Сохранить протокол подписи", false,
                    () -> export("evidence", "application/json", safeTitle(doc) + "-подпись.json")), 8);
        }
        if (localMode) {
            if ("pending".equals(status)) addLocalActions(doc);
            return;
        }
        if ("pending".equals(status)) {
            String delivery = doc.optString("invitation");
            if (!"accepted".equals(delivery)) append(page, button("Отправить ссылку по СМС", true, this::sendInvitation), 8);
            append(page, button("Поделиться ссылкой", false, () -> {
                Intent intent = new Intent(Intent.ACTION_SEND).setType("text/plain");
                intent.putExtra(Intent.EXTRA_TEXT, "Документ на подпись в Kvartal Group ЭДО\n" + doc.optString("link"));
                startActivity(Intent.createChooser(intent, "Поделиться ссылкой"));
            }), 8);
            append(page, button("Отозвать ссылку", false, () -> new AlertDialog.Builder(this)
                    .setTitle("Отозвать ссылку?")
                    .setMessage("Клиент потеряет доступ к документу.")
                    .setNegativeButton("Назад", null)
                    .setPositiveButton("Отозвать", (dialog, which) ->
                            run(() -> api.json(path() + "/cancel", new JSONObject()), this::openDetails))
                    .show()), 8);
        }
        append(page, button("Обновить статус", false,
                () -> run(() -> api.json(path(), null), this::openDetails)), 8);
    }

    private void addLocalActions(JSONObject doc) {
        append(page, text("Передайте клиенту PDF отдельно. Отправьте код по СМС и внесите его после ответа клиента.",
                14, MUTED, false), 12);
        String id = doc.optString("id");
        append(page, button("Создать СМС с кодом", false, () -> run(() -> local.issue(id), code -> {
            String message = "Kvartal Group ЭДО. Документ «" + doc.optString("title")
                    + "». Если согласны с документом, ответьте на это СМС: Подтверждаю, код " + code + ".";
            Intent sms = new Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", doc.optString("phone"), null))
                    .putExtra("sms_body", message);
            try {
                startActivity(sms);
            } catch (android.content.ActivityNotFoundException error) {
                new AlertDialog.Builder(this).setTitle("Текст СМС").setMessage(message)
                        .setPositiveButton("Закрыть", null).show();
            }
        })), 8);
        EditText code = field(page, "Код из ответа клиента", "6 цифр", InputType.TYPE_CLASS_NUMBER, 6);
        append(page, button("Записать подтверждение", true, () -> {
            String response = code.getText().toString();
            if (!response.matches("[0-9]{6}")) {
                notifyUser("Введите шесть цифр из ответа клиента.");
                return;
            }
            hideKeyboard();
            run(() -> local.confirm(id, response), this::openDetails);
        }), 12);
    }

    private void sendInvitation() {
        String documentPath = path();
        run(() -> {
            try {
                return api.json(documentPath + "/invite", new JSONObject());
            } catch (Exception error) {
                JSONObject latest = api.json(documentPath, null);
                if (!"accepted".equals(latest.optString("invitation"))) {
                    latest.put("notification", errorMessage(error));
                }
                return latest;
            }
        }, doc -> {
            openDetails(doc);
            notifyUser(doc.optString("notification",
                    "demo".equals(mode) ? "СМС сохранено на тестовом сервере." : "СМС принято к отправке."));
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
                byte[] bytes = localMode ? local.download(destination) : api.download(destination);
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
            case "signed": return doc.optBoolean("local") ? "Подтверждение записано вручную" : "Подписан";
            case "cancelled": return "Отозван";
            case "expired": return "Ссылка истекла";
            default:
                switch (doc.optString("invitation")) {
                    case "accepted": return "Ожидает подписи";
                    case "failed": return "Ошибка отправки СМС";
                    case "sending": return "Отправка СМС";
                    default: return "Готов к отправке";
                }
        }
    }

    private static int statusColor(JSONObject doc) {
        if ("signed".equals(doc.optString("status"))) return 0xff126347;
        if ("failed".equals(doc.optString("invitation"))) return RED;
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
        switch (screen) {
            case "sign-pdf": showSigningDocument(); break;
            case "sign-document": showSigningEntry(signingLink.api.base + signingLink.path); break;
            case "sign-entry": goHome(); break;
            default:
                if ("settings".equals(screen)) goHome();
                else if ((api != null || localMode) && !"dashboard".equals(screen)) showDashboard();
                else super.onBackPressed();
        }
    }

    private void goHome() {
        signingLink = null;
        signingInfo = null;
        signingPdf = null;
        if (api == null && !localMode) {
            openLocal();
        } else {
            showDashboard();
            refresh(null);
        }
    }
}
