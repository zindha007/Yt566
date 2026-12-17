package com.spendwise.expensetracker;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.text.Spanned;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Instant translucent quick-entry popup sheet launched directly from Android
 * Quick Settings toggle tiles (Add Expense / Add Income).
 * Uses zero WebView, minimal RAM, and no overlay/floating permissions.
 * Displays zero account balances or history (write-only quick capture).
 */
public class QuickEntryActivity extends AppCompatActivity {

    private static final String[] DEFAULT_EXPENSE_CATS = {
        "Chai & Snacks", "Food & Dining", "Groceries & Milk", "Auto & Travel",
        "Bills & Recharge", "Shopping", "Medical & Health", "Rent & Housing",
        "EMI & Loans", "Entertainment"
    };
    private static final String[] DEFAULT_INCOME_CATS = {
        "Salary", "Freelance", "Business", "Investments", "Rental Income", "Other Income"
    };
    private static final String[] PAYMENT_LABELS = { "UPI", "Cash", "Card", "Bank" };
    private static final String[] PAYMENT_VALUES = { "UPI", "Cash", "Card", "Bank Transfer" };

    private boolean isLight = false;
    private int accentExpense = 0xFFED5564;
    private final int accentIncome = 0xFF16C47F;
    private String currencyCode = "INR";
    private String currencySymbol = "\u20B9";
    private int currencyDecimals = 2;
    private final List<String> expenseCats = new ArrayList<>();
    private final List<String> incomeCats = new ArrayList<>();

    private boolean isIncomeMode = false;
    private String selectedCategory = "Chai & Snacks";
    private String selectedPayment = "UPI";

    private LinearLayout card;
    private TextView tabExpense;
    private TextView tabIncome;
    private LinearLayout amountBox;
    private TextView symbolView;
    private EditText amountInput;
    private TextView metaBadge;
    private LinearLayout categoryRow;
    private LinearLayout paymentRow;
    private EditText noteInput;
    private TextView saveBtn;
    private boolean saving = false;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0);
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0);
        }

        Window w = getWindow();
        if (w != null) {
            WindowCompat.setDecorFitsSystemWindows(w, false);
            w.setStatusBarColor(Color.TRANSPARENT);
            w.setNavigationBarColor(Color.TRANSPARENT);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.dimAmount = 0.56f;
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            lp.height = WindowManager.LayoutParams.MATCH_PARENT;
            w.setAttributes(lp);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }

        loadQuickPrefs();
        String action = getIntent() != null ? getIntent().getStringExtra("quick_tile_action") : "expense";
        isIncomeMode = "income".equalsIgnoreCase(action);
        selectedCategory = isIncomeMode ? incomeCats.get(0) : expenseCats.get(0);
        selectedPayment = isIncomeMode ? "Bank Transfer" : "UPI";

        buildUi();
        refreshModeUi();
        animateCardInIfAllowed();
        focusAmountKeyboard();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent == null) return;
        String action = intent.getStringExtra("quick_tile_action");
        boolean nextIncome = "income".equalsIgnoreCase(action);
        if (nextIncome != isIncomeMode) {
            setMode(nextIncome);
        }
        focusAmountKeyboard();
    }

    private void loadQuickPrefs() {
        JSONObject p = QuickEntryStore.loadPrefs(this);
        isLight = p.optBoolean("isLight", false);
        currencyCode = p.optString("currency", "INR");
        if (currencyCode.isEmpty()) currencyCode = "INR";
        currencySymbol = p.optString("symbol", "\u20B9");
        if (currencySymbol.isEmpty()) currencySymbol = currencyCode;
        int dec = p.optInt("decimals", 2);
        currencyDecimals = (dec == 0 || dec == 3) ? dec : 2;

        String hex = p.optString("accentHex", "#ed5564");
        try {
            if (hex != null && hex.startsWith("#")) {
                accentExpense = Color.parseColor(hex);
            }
        } catch (Exception ignored) {
            accentExpense = 0xFFED5564;
        }

        expenseCats.clear();
        JSONArray ec = p.optJSONArray("expenseCategories");
        if (ec != null) {
            for (int i = 0; i < ec.length() && expenseCats.size() < 16; i++) {
                String name = ec.optString(i, "").trim();
                if (!name.isEmpty()) expenseCats.add(name);
            }
        }
        if (expenseCats.isEmpty()) {
            for (String s : DEFAULT_EXPENSE_CATS) expenseCats.add(s);
        }

        incomeCats.clear();
        JSONArray ic = p.optJSONArray("incomeCategories");
        if (ic != null) {
            for (int i = 0; i < ic.length() && incomeCats.size() < 12; i++) {
                String name = ic.optString(i, "").trim();
                if (!name.isEmpty()) incomeCats.add(name);
            }
        }
        if (incomeCats.isEmpty()) {
            for (String s : DEFAULT_INCOME_CATS) incomeCats.add(s);
        }
    }

    private void buildUi() {
        final int cardBg = isLight ? 0xFFFFFFFF : 0xFF12141D;
        final int cardBorder = isLight ? 0x1F0F172A : 0x26FFFFFF;
        final int surfaceBg = isLight ? 0xFFF1F5F9 : 0xFF090A0F;
        final int pillTrackBg = isLight ? 0xFFE2E8F0 : 0xFF1B1E2B;
        final int textPrimary = isLight ? 0xFF0F172A : 0xFFF5F5F7;
        final int textMuted = isLight ? 0xFF64748B : 0xFF9CA3AF;

        FrameLayout root = new FrameLayout(this);
        root.setLayoutParams(new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.setBackgroundColor(Color.TRANSPARENT);
        root.setOnClickListener(v -> finish());

        int screenW = getResources().getDisplayMetrics().widthPixels;
        int cardW = Math.min(Math.max(dp(280), screenW - dp(20)), dp(440));

        card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(10), dp(16), dp(16));
        card.setBackground(roundRect(cardBg, dp(26), dp(1), cardBorder));
        card.setElevation(dp(16));
        card.setClickable(true);
        card.setFocusable(true);
        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        cardLp.bottomMargin = dp(10);
        root.addView(card, cardLp);

        // Top drag indicator bar
        View handle = new View(this);
        handle.setBackground(roundRect(isLight ? 0x300F172A : 0x3DFFFFFF, dp(4), 0, 0));
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(38), dp(4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = dp(12);
        card.addView(handle, handleLp);

        // Header row: [Expense | Income] ... [Full] [X]
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(header, lpMatchWrap(0, 0, 0, dp(12)));

        LinearLayout segWrap = new LinearLayout(this);
        segWrap.setOrientation(LinearLayout.HORIZONTAL);
        segWrap.setPadding(dp(3), dp(3), dp(3), dp(3));
        segWrap.setBackground(roundRect(pillTrackBg, dp(999), 0, 0));
        header.addView(segWrap, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        tabExpense = makeSegTab("Expense");
        tabIncome = makeSegTab("Income");
        tabExpense.setOnClickListener(v -> setMode(false));
        tabIncome.setOnClickListener(v -> setMode(true));
        segWrap.addView(tabExpense);
        segWrap.addView(tabIncome);

        View spacer = new View(this);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView fullBtn = new TextView(this);
        fullBtn.setText("Full \u2197");
        fullBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        fullBtn.setTypeface(Typeface.DEFAULT_BOLD);
        fullBtn.setTextColor(textMuted);
        fullBtn.setPadding(dp(11), dp(6), dp(11), dp(6));
        fullBtn.setBackground(roundRect(pillTrackBg, dp(999), 0, 0));
        fullBtn.setOnClickListener(v -> openFullApp());
        LinearLayout.LayoutParams fullLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fullLp.rightMargin = dp(8);
        header.addView(fullBtn, fullLp);

        TextView closeBtn = new TextView(this);
        closeBtn.setText("\u2715");
        closeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        closeBtn.setTypeface(Typeface.DEFAULT_BOLD);
        closeBtn.setTextColor(textMuted);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setBackground(roundRect(pillTrackBg, dp(999), 0, 0));
        closeBtn.setContentDescription("Close");
        closeBtn.setOnClickListener(v -> finish());
        header.addView(closeBtn, new LinearLayout.LayoutParams(dp(32), dp(32)));

        // Amount input box
        amountBox = new LinearLayout(this);
        amountBox.setOrientation(LinearLayout.HORIZONTAL);
        amountBox.setGravity(Gravity.CENTER_VERTICAL);
        amountBox.setPadding(dp(16), dp(10), dp(16), dp(10));
        amountBox.setBackground(roundRect(surfaceBg, dp(20), dp(1), cardBorder));
        card.addView(amountBox, lpMatchWrap(0, 0, 0, dp(10)));

        LinearLayout symCol = new LinearLayout(this);
        symCol.setOrientation(LinearLayout.VERTICAL);
        amountBox.addView(symCol, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        symbolView = new TextView(this);
        symbolView.setText(currencySymbol);
        symbolView.setTextSize(TypedValue.COMPLEX_UNIT_SP, currencySymbol.length() > 2 ? 18f : 26f);
        symbolView.setTypeface(Typeface.DEFAULT_BOLD);
        symbolView.setTextColor(textMuted);
        symCol.addView(symbolView);

        metaBadge = new TextView(this);
        metaBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        metaBadge.setTypeface(Typeface.DEFAULT_BOLD);
        metaBadge.setTextColor(textMuted);
        symCol.addView(metaBadge);

        amountInput = new EditText(this);
        amountInput.setBackground(null);
        amountInput.setHint("0");
        amountInput.setHintTextColor(isLight ? 0xFF94A3B8 : 0xFF4B5563);
        amountInput.setTextColor(textPrimary);
        amountInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 32f);
        amountInput.setTypeface(Typeface.DEFAULT_BOLD);
        amountInput.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        amountInput.setSingleLine(true);
        amountInput.setPadding(dp(12), dp(2), 0, dp(2));
        amountInput.setInputType(currencyDecimals > 0
            ? (InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL)
            : InputType.TYPE_CLASS_NUMBER);
        amountInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
        amountInput.setFilters(new InputFilter[]{
            new InputFilter.LengthFilter(12),
            new DecimalDigitsFilter(currencyDecimals)
        });
        amountInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                attemptSave();
                return true;
            }
            return false;
        });
        amountBox.addView(amountInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // Quick-add chips
        HorizontalScrollView quickScroll = makeHScroll();
        card.addView(quickScroll, lpMatchWrap(0, 0, 0, dp(10)));
        LinearLayout quickRow = new LinearLayout(this);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        quickScroll.addView(quickRow);
        int[] steps = getQuickSteps();
        for (int step : steps) {
            final int addVal = step;
            TextView chip = new TextView(this);
            chip.setText("+" + currencySymbol + step);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            chip.setTypeface(Typeface.DEFAULT_BOLD);
            chip.setTextColor(textPrimary);
            chip.setPadding(dp(12), dp(6), dp(12), dp(6));
            chip.setBackground(roundRect(pillTrackBg, dp(999), 0, 0));
            chip.setOnClickListener(v -> addQuickAmount(addVal));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.rightMargin = dp(8);
            quickRow.addView(chip, clp);
        }

        // Category label + chips
        TextView catLabel = makeSectionLabel("CATEGORY", textMuted);
        card.addView(catLabel, lpMatchWrap(dp(2), 0, 0, dp(6)));

        HorizontalScrollView catScroll = makeHScroll();
        card.addView(catScroll, lpMatchWrap(0, 0, 0, dp(10)));
        categoryRow = new LinearLayout(this);
        categoryRow.setOrientation(LinearLayout.HORIZONTAL);
        catScroll.addView(categoryRow);

        // Payment mode pills
        HorizontalScrollView payScroll = makeHScroll();
        card.addView(payScroll, lpMatchWrap(0, 0, 0, dp(10)));
        paymentRow = new LinearLayout(this);
        paymentRow.setOrientation(LinearLayout.HORIZONTAL);
        payScroll.addView(paymentRow);

        // Optional note field
        noteInput = new EditText(this);
        noteInput.setHint("Note (optional, e.g. Tea, Auto)");
        noteInput.setHintTextColor(textMuted);
        noteInput.setTextColor(textPrimary);
        noteInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        noteInput.setSingleLine(true);
        noteInput.setEllipsize(TextUtils.TruncateAt.END);
        noteInput.setPadding(dp(14), dp(10), dp(14), dp(10));
        noteInput.setBackground(roundRect(surfaceBg, dp(14), dp(1), cardBorder));
        noteInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        noteInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
        noteInput.setFilters(new InputFilter[]{ new InputFilter.LengthFilter(64) });
        noteInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                attemptSave();
                return true;
            }
            return false;
        });
        card.addView(noteInput, lpMatchWrap(0, 0, 0, dp(12)));

        // Save button
        saveBtn = new TextView(this);
        saveBtn.setGravity(Gravity.CENTER);
        saveBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        saveBtn.setTypeface(Typeface.DEFAULT_BOLD);
        saveBtn.setTextColor(0xFFFFFFFF);
        saveBtn.setOnClickListener(v -> attemptSave());
        LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        card.addView(saveBtn, saveLp);

        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                | WindowInsetsCompat.Type.displayCutout());
            Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            int bottom = Math.max(bars.bottom, ime.bottom);
            v.setPadding(bars.left, bars.top, bars.right, bottom);
            return insets;
        });

        setContentView(root);
        ViewCompat.requestApplyInsets(root);
    }

    private int[] getQuickSteps() {
        if (currencyDecimals == 0) return new int[]{ 100, 500, 1000, 5000 };
        if ("\u20B9".equals(currencySymbol) || "INR".equals(currencyCode)
            || "PKR".equals(currencyCode) || "LKR".equals(currencyCode)
            || "NPR".equals(currencyCode) || "BDT".equals(currencyCode)) {
            return new int[]{ 20, 50, 100, 500 };
        }
        return new int[]{ 5, 10, 20, 50 };
    }

    private void setMode(boolean income) {
        isIncomeMode = income;
        List<String> list = isIncomeMode ? incomeCats : expenseCats;
        if (!list.contains(selectedCategory)) {
            selectedCategory = list.get(0);
        }
        selectedPayment = isIncomeMode ? "Bank Transfer" : "UPI";
        refreshModeUi();
    }

    private void refreshModeUi() {
        int activeColor = isIncomeMode ? accentIncome : accentExpense;
        int inactiveText = isLight ? 0xFF475569 : 0xFF9CA3AF;
        int surfaceBg = isLight ? 0xFFF1F5F9 : 0xFF090A0F;

        tabExpense.setBackground(isIncomeMode ? null : roundRect(accentExpense, dp(999), 0, 0));
        tabExpense.setTextColor(isIncomeMode ? inactiveText : 0xFFFFFFFF);
        tabIncome.setBackground(isIncomeMode ? roundRect(accentIncome, dp(999), 0, 0) : null);
        tabIncome.setTextColor(isIncomeMode ? 0xFFFFFFFF : inactiveText);

        int tintBorder = withAlpha(activeColor, isLight ? 0x66 : 0x55);
        amountBox.setBackground(roundRect(surfaceBg, dp(20), dp(1), tintBorder));
        symbolView.setTextColor(activeColor);
        metaBadge.setText(currencyCode + " \u00B7 " + selectedPayment);

        saveBtn.setText(isIncomeMode ? "Save Income" : "Save Expense");
        saveBtn.setBackground(roundRect(activeColor, dp(16), 0, 0));

        rebuildCategoryChips(activeColor);
        rebuildPaymentChips(activeColor);
    }

    private void rebuildCategoryChips(int activeColor) {
        categoryRow.removeAllViews();
        List<String> list = isIncomeMode ? incomeCats : expenseCats;
        int offBg = isLight ? 0xFFF1F5F9 : 0xFF1B1E2B;
        int offBorder = isLight ? 0x1A0F172A : 0x18FFFFFF;
        int offText = isLight ? 0xFF334155 : 0xFFD1D5DB;

        for (final String cat : list) {
            boolean active = cat.equals(selectedCategory);
            TextView tv = new TextView(this);
            tv.setText(cat);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            tv.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            tv.setTextColor(active ? 0xFFFFFFFF : offText);
            tv.setPadding(dp(13), dp(7), dp(13), dp(7));
            tv.setBackground(roundRect(active ? activeColor : offBg, dp(999), active ? 0 : dp(1), offBorder));
            tv.setOnClickListener(v -> {
                selectedCategory = cat;
                rebuildCategoryChips(activeColor);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            categoryRow.addView(tv, lp);
        }
    }

    private void rebuildPaymentChips(int activeColor) {
        paymentRow.removeAllViews();
        int offBg = isLight ? 0xFFF1F5F9 : 0xFF1B1E2B;
        int offText = isLight ? 0xFF475569 : 0xFF9CA3AF;

        for (int i = 0; i < PAYMENT_LABELS.length; i++) {
            final String label = PAYMENT_LABELS[i];
            final String value = PAYMENT_VALUES[i];
            boolean active = value.equals(selectedPayment);
            TextView tv = new TextView(this);
            tv.setText(label);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            tv.setTypeface(Typeface.DEFAULT_BOLD);
            tv.setTextColor(active ? activeColor : offText);
            tv.setPadding(dp(11), dp(5), dp(11), dp(5));
            tv.setBackground(roundRect(
                active ? withAlpha(activeColor, 0x26) : offBg,
                dp(999),
                active ? dp(1) : 0,
                active ? withAlpha(activeColor, 0x66) : 0
            ));
            tv.setOnClickListener(v -> {
                selectedPayment = value;
                metaBadge.setText(currencyCode + " \u00B7 " + selectedPayment);
                rebuildPaymentChips(activeColor);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            paymentRow.addView(tv, lp);
        }
    }

    private void addQuickAmount(int delta) {
        double cur = parseAmount();
        double next = cur + delta;
        if (next > 999999999d) next = 999999999d;
        String formatted = formatPlainAmount(next);
        amountInput.setText(formatted);
        amountInput.setSelection(formatted.length());
    }

    private double parseAmount() {
        try {
            String raw = amountInput.getText().toString().replace(",", "").trim();
            if (raw.isEmpty() || ".".equals(raw)) return 0d;
            double v = Double.parseDouble(raw);
            return Double.isFinite(v) && v > 0d ? v : 0d;
        } catch (Exception e) {
            return 0d;
        }
    }

    private String formatPlainAmount(double v) {
        if (currencyDecimals == 0 || Math.abs(v - Math.rint(v)) < 1e-6) {
            return String.format(Locale.US, "%.0f", v);
        }
        return String.format(Locale.US, "%." + currencyDecimals + "f", v);
    }

    private void attemptSave() {
        if (saving) return;
        double val = parseAmount();
        if (val <= 0d) {
            Toast.makeText(getApplicationContext(), "Enter an amount", Toast.LENGTH_SHORT).show();
            focusAmountKeyboard();
            return;
        }
        saving = true;
        try {
            double factor = Math.pow(10d, currencyDecimals);
            double rounded = Math.round(val * factor) / factor;
            Date now = new Date();
            String dateStr = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now);
            String timeStr = new SimpleDateFormat("hh:mm a", Locale.US).format(now);
            String note = noteInput.getText() != null ? noteInput.getText().toString().trim() : "";
            String desc = note.isEmpty() ? selectedCategory : note;
            String id = "qt-" + System.currentTimeMillis() + "-" + (1000 + (int) (Math.random() * 9000));

            JSONObject entry = new JSONObject();
            entry.put("id", id);
            entry.put("type", isIncomeMode ? "income" : "expense");
            entry.put("amount", rounded);
            entry.put("category", selectedCategory);
            entry.put("description", desc);
            entry.put("date", dateStr);
            entry.put("time", timeStr);
            entry.put("paymentMethod", selectedPayment);
            entry.put("notes", "");
            entry.put("billImage", "");

            boolean ok = QuickEntryStore.enqueueEntry(this, entry);
            if (ok) {
                MainActivity.notifyPendingQuickEntries();
                Toast.makeText(
                    getApplicationContext(),
                    "Saved " + currencySymbol + formatPlainAmount(rounded) + " \u00B7 " + selectedCategory,
                    Toast.LENGTH_SHORT
                ).show();
                finish();
            } else {
                saving = false;
                Toast.makeText(getApplicationContext(), "Could not save, please retry", Toast.LENGTH_SHORT).show();
            }
        } catch (Exception e) {
            saving = false;
            Toast.makeText(getApplicationContext(), "Could not save, please retry", Toast.LENGTH_SHORT).show();
        }
    }

    private void openFullApp() {
        try {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            i.putExtra("quick_tile_action", isIncomeMode ? "income" : "expense");
            startActivity(i);
        } catch (Exception ignored) {}
        finish();
    }

    private void animateCardInIfAllowed() {
        try {
            float scale = Settings.Global.getFloat(getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
            if (scale <= 0f) return;
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am != null && am.isLowRamDevice()) return;
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null && pm.isPowerSaveMode()) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && pm != null
                && pm.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_SEVERE) {
                return;
            }
            card.setTranslationY(dp(28));
            card.setAlpha(0f);
            card.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(150L)
                .setInterpolator(new DecelerateInterpolator())
                .start();
        } catch (Exception ignored) {}
    }

    private void focusAmountKeyboard() {
        if (amountInput == null) return;
        amountInput.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            amountInput.requestFocus();
            try {
                Window w = getWindow();
                if (w != null) {
                    WindowInsetsControllerCompat ctrl = WindowCompat.getInsetsController(w, amountInput);
                    if (ctrl != null) ctrl.show(WindowInsetsCompat.Type.ime());
                }
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(amountInput, InputMethodManager.SHOW_IMPLICIT);
            } catch (Exception ignored) {}
        });
    }

    @Override
    public void finish() {
        super.finish();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overridePendingTransition(0, 0);
        }
    }

    private TextView makeSegTab(String label) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(14), dp(6), dp(14), dp(6));
        return tv;
    }

    private TextView makeSectionLabel(String text, int color) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setLetterSpacing(0.08f);
        tv.setTextColor(color);
        return tv;
    }

    private HorizontalScrollView makeHScroll() {
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        return hsv;
    }

    private GradientDrawable roundRect(int fill, int radiusPx, int strokePx, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(radiusPx);
        d.setColor(fill);
        if (strokePx > 0) d.setStroke(strokePx, strokeColor);
        return d;
    }

    private LinearLayout.LayoutParams lpMatchWrap(int l, int t, int r, int b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(l, t, r, b);
        return lp;
    }

    private int withAlpha(int color, int alphaByte) {
        return (color & 0x00FFFFFF) | ((alphaByte & 0xFF) << 24);
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private static final class DecimalDigitsFilter implements InputFilter {
        private final int maxDecimals;
        DecimalDigitsFilter(int maxDecimals) { this.maxDecimals = Math.max(0, maxDecimals); }

        @Override
        public CharSequence filter(CharSequence source, int start, int end, Spanned dest, int dstart, int dend) {
            String next = dest.subSequence(0, dstart).toString()
                + source.subSequence(start, end).toString()
                + dest.subSequence(dend, dest.length()).toString();
            if (next.isEmpty()) return null;
            int dotCount = 0;
            int dotIdx = -1;
            for (int i = 0; i < next.length(); i++) {
                char c = next.charAt(i);
                if (c == '.') {
                    if (maxDecimals == 0) return "";
                    dotCount++;
                    dotIdx = i;
                    if (dotCount > 1) return "";
                } else if (c < '0' || c > '9') {
                    return "";
                }
            }
            if (dotIdx >= 0 && (next.length() - dotIdx - 1) > maxDecimals) {
                return "";
            }
            return null;
        }
    }
}
