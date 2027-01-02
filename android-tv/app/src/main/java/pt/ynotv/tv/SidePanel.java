package pt.ynotv.tv;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Consumer;

/** Menu that slides in from the right, with pages that can be opened from each other. */
final class SidePanel {
    static final class Item {
        final String title;
        String detail = "";
        Boolean checked;
        Runnable action;

        Item(String title) { this.title = title; }
    }

    interface Page { void fill(List<Item> items); }

    private static final class Entry {
        final String title;
        final Page page;
        int position;

        Entry(String title, Page page) {
            this.title = title;
            this.page = page;
        }
    }

    private final Activity host;
    private final Deque<Entry> pages = new ArrayDeque<>();
    private final List<Item> items = new ArrayList<>();
    private Dialog dialog;
    private TextView heading;
    private ListView list;
    private Runnable closed;

    SidePanel(Activity host) { this.host = host; }

    static Item item(List<Item> items, String title, String detail, Runnable action) {
        Item item = new Item(title);
        item.detail = detail;
        item.action = action;
        items.add(item);
        return item;
    }

    void onClose(Runnable action) { closed = action; }

    void open(String title, Page page) {
        if (dialog == null) create();
        else if (!pages.isEmpty()) pages.peek().position = list.getSelectedItemPosition();
        pages.push(new Entry(title, page));
        render();
        if (!dialog.isShowing()) dialog.show();
    }

    /** Redraw the current page after a value changed. */
    void refresh() {
        if (pages.isEmpty()) return;
        pages.peek().position = list.getSelectedItemPosition();
        render();
    }

    void back() {
        if (pages.size() > 1) {
            pages.pop();
            render();
        } else close();
    }

    void close() {
        if (dialog != null) dialog.dismiss();
    }

    private void render() {
        Entry entry = pages.peek();
        heading.setText(entry.title);
        items.clear();
        entry.page.fill(items);
        ((BaseAdapter) list.getAdapter()).notifyDataSetChanged();
        list.setSelection(Math.max(0, entry.position));
        list.requestFocus();
    }

    private int dp(int value) { return Math.round(value * host.getResources().getDisplayMetrics().density); }

    private void create() {
        dialog = new Dialog(host, R.style.SidePanel);
        LinearLayout column = new LinearLayout(host);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setBackgroundColor(Prefs.panel(host));
        heading = new TextView(host);
        heading.setTextColor(Color.WHITE);
        heading.setTextSize(22);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setPadding(dp(22), dp(16), dp(22), dp(16));
        heading.setBackgroundColor(0x40FFFFFF);
        column.addView(heading, -1, -2);
        list = new ListView(host);
        list.setDivider(null);
        list.setSelector(new ColorDrawable(0xB0E0212F));
        list.setDrawSelectorOnTop(false);
        list.setAdapter(new Rows());
        list.setOnItemClickListener((p, v, index, id) -> {
            Item item = items.get(index);
            if (item.action != null) item.action.run();
        });
        list.setOnKeyListener((v, key, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN || key != KeyEvent.KEYCODE_DPAD_LEFT) return false;
            back();
            return true;
        });
        column.addView(list, -1, -1);
        dialog.setContentView(column);
        dialog.setOnKeyListener((d, key, event) -> {
            if (key != KeyEvent.KEYCODE_BACK) return false;
            if (event.getAction() == KeyEvent.ACTION_UP) back();
            return true;
        });
        dialog.setOnDismissListener(d -> {
            pages.clear();
            dialog = null;
            if (closed != null) closed.run();
        });
        WindowManager.LayoutParams place = dialog.getWindow().getAttributes();
        place.gravity = Gravity.END;
        place.width = Math.min(dp(380), host.getResources().getDisplayMetrics().widthPixels * 4 / 5);
        place.height = ViewGroup.LayoutParams.MATCH_PARENT;
        dialog.getWindow().setAttributes(place);
        dialog.show();
        dialog.getWindow().setLayout(place.width, place.height);
    }

    /** Ask for a line of text. */
    void ask(String title, String current, boolean secret, Consumer<String> done) {
        EditText input = new EditText(host);
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_TEXT
                | (secret ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        input.setText(current);
        new AlertDialog.Builder(host).setTitle(title).setView(input)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, w) -> done.accept(input.getText().toString().trim()))
                .show();
        input.requestFocus();
    }

    /** A page of single choices. */
    void choose(String title, String[] choices, int current, Consumer<Integer> done) {
        open(title, rows -> {
            for (int i = 0; i < choices.length; i++) {
                int index = i;
                item(rows, choices[i], "", () -> {
                    done.accept(index);
                    back();
                }).checked = i == current;
            }
        });
    }

    private final class Rows extends BaseAdapter {
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int i) { return items.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int i, View convert, ViewGroup parent) {
            LinearLayout row = (LinearLayout) convert;
            if (row == null) {
                row = new LinearLayout(host);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(22), dp(11), dp(22), dp(11));
                LinearLayout words = new LinearLayout(host);
                words.setOrientation(LinearLayout.VERTICAL);
                TextView title = new TextView(host);
                title.setTextColor(Color.WHITE);
                title.setTextSize(16);
                TextView detail = new TextView(host);
                detail.setTextColor(0xFFB9B9C0);
                detail.setTextSize(12);
                words.addView(title);
                words.addView(detail);
                row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
                TextView mark = new TextView(host);
                mark.setTextSize(20);
                row.addView(mark);
            }
            Item item = items.get(i);
            LinearLayout words = (LinearLayout) row.getChildAt(0);
            ((TextView) words.getChildAt(0)).setText(item.title);
            TextView detail = (TextView) words.getChildAt(1);
            detail.setText(item.detail);
            detail.setVisibility(item.detail.isEmpty() ? View.GONE : View.VISIBLE);
            TextView mark = (TextView) row.getChildAt(1);
            mark.setText(item.checked == null ? "" : item.checked ? "●" : "○");
            mark.setTextColor(item.checked != null && item.checked ? 0xFFFF4552 : 0xFF888890);
            return row;
        }
    }
}
