package ru.kvartalgroup.edo;

import android.Manifest;
import android.content.Context;
import android.os.Build;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

final class SimPhone {
    static final String[] PERMISSIONS = {
        Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_PHONE_NUMBERS
    };

    private SimPhone() {}

    static List<String> numbers(Context context) {
        LinkedHashSet<String> numbers = new LinkedHashSet<>();
        SubscriptionManager subscriptions = context.getSystemService(SubscriptionManager.class);
        TelephonyManager phone = context.getSystemService(TelephonyManager.class);
        if (subscriptions == null || phone == null) return new ArrayList<>(numbers);
        List<SubscriptionInfo> active = subscriptions.getActiveSubscriptionInfoList();
        if (active != null) {
            for (SubscriptionInfo subscription : active) {
                int id = subscription.getSubscriptionId();
                String raw = Build.VERSION.SDK_INT >= 33 ? subscriptions.getPhoneNumber(id)
                        : phone.createForSubscriptionId(id).getLine1Number();
                String number = normalize(raw);
                if (!number.isEmpty()) numbers.add(number);
            }
        }
        return new ArrayList<>(numbers);
    }

    private static String normalize(String raw) {
        String value = raw == null ? "" : raw.replaceAll("[ ()-]", "");
        if (value.matches("[78]\\d{10}")) value = "+7" + value.substring(1);
        return value.matches("\\+7\\d{10}") ? value : "";
    }
}
