package pt.ynotv.tv;

import android.app.Activity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.text.DecimalFormat;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static android.view.View.GONE;
import static android.view.View.VISIBLE;

/** Two recycled lists with explicit focus movement between the three columns. */
final class LibraryView {
    interface Actions {
        void watch(int index);
        void chooseGroup(int index);
        void favorite(int index);
    }

    private final Activity host;
    private final ListView groups, channels;
    private final View detail, watch, manage, search;
    private final TextView empty, heading, favorite, category, name, slot, program, next;
    private final ProgressBar progress;
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm", Locale.ROOT);
    private final DecimalFormat stationNumber = new DecimalFormat("0");
    private final GroupRows left = new GroupRows();
    private final ChannelRows center = new ChannelRows();
    private Catalogue data;
    private Guide guide = Guide.empty();
    private List<Channel> visible = Collections.emptyList();
    private Set<String> favorites;
    private int group = -1;
    private int selected;
    private final boolean touch;
    private boolean showDetails;
    private final Actions actions;

    LibraryView(Activity host, Actions actions) {
        this.host = host;
        this.actions = actions;
        touch = !DeviceUi.television(host);
        showDetails = !touch;
        groups = host.findViewById(R.id.groups);
        channels = host.findViewById(R.id.channels);
        empty = host.findViewById(R.id.empty);
        heading = host.findViewById(R.id.heading);
        detail = host.findViewById(R.id.detail);
        favorite = host.findViewById(R.id.favorite);
        watch = host.findViewById(R.id.watch);
        manage = host.findViewById(R.id.manage);
        search = host.findViewById(R.id.search);
        category = host.findViewById(R.id.category);
        name = host.findViewById(R.id.name);
        slot = host.findViewById(R.id.slot);
        program = host.findViewById(R.id.program);
        progress = host.findViewById(R.id.progress);
        next = host.findViewById(R.id.next);

        if (touch) {
            heading.setOnClickListener(v -> {
                if (data == null) return;
                new android.app.AlertDialog.Builder(host).setTitle(R.string.touch_choices)
                        .setSingleChoiceItems(data.categories.toArray(new String[0]), group,
                                (d, i) -> { d.dismiss(); actions.chooseGroup(i); }).show();
            });
            for (View button : new View[]{watch, favorite}) {
                button.getLayoutParams().height = DeviceUi.dp(host, 48);
            }
        }
        groups.setAdapter(left);
        channels.setAdapter(center);
        channels.setEmptyView(empty);
        groups.setOnItemClickListener((parent, view, index, id) -> actions.chooseGroup(index));
        channels.setOnItemClickListener((parent, view, index, id) -> {
            if (touch && showDetails) {
                selected = index;
                update();
                center.notifyDataSetChanged();
            } else actions.watch(index);
        });
        channels.setOnItemLongClickListener((parent, view, index, id) -> {
            if (touch) {
                selected = index;
                update();
                Channel target = visible.get(index);
                String text = slot.getText() + "\n" + program.getText()
                        + (next.getVisibility() == VISIBLE ? "\n" + next.getText() : "");
                new android.app.AlertDialog.Builder(host).setTitle(target.name).setMessage(text)
                        .setPositiveButton(R.string.watch, (d, w) -> {
                            if (index < visible.size() && visible.get(index) == target) actions.watch(index);
                        }).setNegativeButton(R.string.close, null).show();
            } else actions.favorite(index);
            return true;
        });
        channels.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View v, int index, long id) {
                if (!touch && index >= 0 && index < visible.size()) {
                    selected = index;
                    update();
                }
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        watch.setOnClickListener(v -> actions.watch(selected));
        favorite.setOnClickListener(v -> actions.favorite(selected));
        View.OnKeyListener details = (v, key, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (key == KeyEvent.KEYCODE_DPAD_LEFT) {
                focus(selected);
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_DOWN && v == watch) return favorite.requestFocus();
            if (key == KeyEvent.KEYCODE_DPAD_UP) return (v == watch ? manage : watch).requestFocus();
            return false;
        };
        watch.setOnKeyListener(details);
        favorite.setOnKeyListener(details);
        groups.setOnKeyListener((v, key, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                actions.chooseGroup(groups.getSelectedItemPosition());
                return true;
            }
            return key == KeyEvent.KEYCODE_DPAD_UP && groups.getSelectedItemPosition() == 0 && host.findViewById(R.id.sports).requestFocus();
        });
        channels.setOnKeyListener((v, key, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (key == KeyEvent.KEYCODE_DPAD_LEFT) {
                groups.requestFocus();
                groups.setSelection(Math.max(0, group));
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT) return watch.requestFocus();
            return key == KeyEvent.KEYCODE_DPAD_UP && channels.getSelectedItemPosition() == 0 && search.requestFocus();
        });
        View.OnKeyListener down = (v, key, ev) -> {
            if (key != KeyEvent.KEYCODE_DPAD_DOWN || ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            focus(selected);
            return true;
        };
        search.setOnKeyListener(down);
        manage.setOnKeyListener(down);
    }

    int touchHint() {
        return showDetails ? R.string.touch_tablet_hint : R.string.touch_hint;
    }

    void panes(boolean columns, boolean full) {
        DeviceUi.picker(heading, !columns);
        showDetails = full;
        TextView status = host.findViewById(R.id.status);
        if (Integer.valueOf(R.string.hint).equals(status.getTag())) status.setText(touchHint());
        detail.setVisibility(!full ? GONE : visible.isEmpty() ? View.INVISIBLE : VISIBLE);
        center.notifyDataSetChanged();
        update();
    }

    void bind(Catalogue data, Set<String> favorites, Guide guide) {
        this.data = data;
        this.favorites = favorites;
        this.guide = guide;
        left.notifyDataSetChanged();
    }

    void clear() {
        visible = Collections.emptyList();
        center.notifyDataSetChanged();
    }

    void show(List<Channel> rows, int group, String query, int index) {
        visible = rows;
        this.group = group;
        String label = group >= 0 ? data.categories.get(group) : host.getString(R.string.search_label, query);
        heading.setText(host.getString(R.string.heading, rows.size(), label.toUpperCase(Locale.ROOT)));
        empty.setText(group == Catalogue.FAVORITES ? (touch ? R.string.touch_empty : R.string.favorite_empty)
                : group == Catalogue.HISTORY ? R.string.history_empty : R.string.search_empty);
        left.notifyDataSetChanged();
        center.notifyDataSetChanged();
        detail.setVisibility(!showDetails ? GONE : rows.isEmpty() ? View.INVISIBLE : VISIBLE);
        groups.setSelection(Math.max(0, group));
        focus(index);
        update();
    }

    void focus(int index) {
        if (visible.isEmpty()) {
            if (group < 0) search.requestFocus();
            else groups.requestFocus();
        } else {
            selected = Math.min(visible.size() - 1, Math.max(0, index));
            if (!touch) channels.requestFocus();
            if (!touch || index == 0 || selected < channels.getFirstVisiblePosition()
                    || selected > channels.getLastVisiblePosition()) channels.setSelection(selected);
            if (touch) update();
        }
    }

    void setGuide(Guide latest) { guide = latest; }

    void refresh(Guide latest) {
        setGuide(latest);
        update();
        // Keep the focus and scroll position, even while the user is holding a direction key.
        for (int i = 0; i < channels.getChildCount(); i++) {
            int position = channels.getFirstVisiblePosition() + i;
            if (position >= 0 && position < visible.size()) center.getView(position, channels.getChildAt(i), channels);
        }
    }

    String subtitle(Channel channel) {
        Guide.Show now = guide.current(guide.key(channel), System.currentTimeMillis());
        return now == null ? Catalogue.category(channel) : now.title;
    }

    private String time(long millis) { return clock.format(new Date(millis)); }

    private void update() {
        if (selected < 0 || selected >= visible.size()) return;
        Channel c = visible.get(selected);
        name.setText(c.name);
        category.setText(Catalogue.category(c).toUpperCase(Locale.ROOT));
        favorite.setText(favorites.contains(data.key(c)) ? R.string.favorite_remove : R.string.favorite_add);
        long now = System.currentTimeMillis();
        Guide.Show show = guide.current(guide.key(c), now);
        Guide.Show later = guide.next(guide.key(c), now);
        progress.setVisibility(show == null ? GONE : VISIBLE);
        if (show == null) {
            slot.setText(R.string.schedule);
            program.setText(R.string.no_info);
        } else {
            slot.setText(host.getString(R.string.now, time(show.start), time(show.end)));
            program.setText(show.title);
            progress.setProgress((int) ((now - show.start) * 1000L / (show.end - show.start)));
        }
        next.setText(later == null ? "" : host.getString(R.string.later, time(later.start), later.title));
        next.setVisibility(later == null ? GONE : VISIBLE);
    }

    private final class GroupRows extends BaseAdapter {
        @Override public int getCount() { return data == null ? 0 : data.categories.size(); }
        @Override public String getItem(int i) { return data.categories.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View convert, ViewGroup parent) {
            TextView label = convert == null ? (TextView) LayoutInflater.from(host).inflate(R.layout.group, parent, false)
                    : (TextView) convert;
            if (touch) label.getLayoutParams().height = DeviceUi.dp(host, 50);
            label.setText(getItem(i));
            label.setTextColor(i == group ? 0xff89e0ff : 0xffe6eefb);
            return label;
        }
    }

    private static final class Row {
        final TextView title, summary, number;
        final TextView star;
        final android.widget.ImageView logo;
        Row(View v) {
            title = v.findViewById(R.id.station);
            number = v.findViewById(R.id.number);
            summary = v.findViewById(R.id.subtitle);
            star = v.findViewById(R.id.star);
            logo = v.findViewById(R.id.logo);
        }
    }

    private final class ChannelRows extends BaseAdapter {
        @Override public int getCount() { return visible.size(); }
        @Override public Channel getItem(int i) { return visible.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View convert, ViewGroup parent) {
            if (convert == null) {
                convert = LayoutInflater.from(host).inflate(R.layout.channel, parent, false);
                convert.setTag(new Row(convert));
            }
            Row row = (Row) convert.getTag();
            Channel c = getItem(i);
            Logos.show(row.logo, c.logo);
            row.number.setText(stationNumber.format(data.number(c)));
            row.title.setText(c.name);
            row.summary.setText(subtitle(c));
            boolean saved = favorites.contains(data.key(c));
            if (touch) {
                row.star.setText(saved ? R.string.favorite_star : R.string.touch_unfilled);
                row.star.setTextColor(saved ? 0xffffd792 : 0xff9aaec8);
                row.star.setTextSize(24);
                row.star.setGravity(android.view.Gravity.CENTER);
                row.star.getLayoutParams().width = row.star.getLayoutParams().height = DeviceUi.dp(host,48);
                row.star.setContentDescription(host.getString(saved ? R.string.touch_unstar : R.string.touch_star, c.name));
                row.star.setOnClickListener(v -> actions.favorite(i));
                row.star.setFocusable(false);
                convert.setBackgroundResource(showDetails && selected == i ? R.drawable.detail : 0);
            } else row.star.setVisibility(saved ? VISIBLE : GONE);
            return convert;
        }
    }
}
