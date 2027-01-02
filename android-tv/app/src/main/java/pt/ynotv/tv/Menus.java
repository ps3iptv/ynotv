package pt.ynotv.tv;

import android.app.AlertDialog;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.List;

/** Settings pages and the guide's long-press menus. */
final class Menus {
    private final MainActivity host;
    private final SidePanel panel;

    Menus(MainActivity host) {
        this.host = host;
        panel = new SidePanel(host);
        panel.onClose(host::menuClosed);
    }

    void settings() {
        panel.open("Settings", rows -> {
            SidePanel.item(rows, "General", "", this::general);
            SidePanel.item(rows, "Playlists", host.playlistName(), this::playlists);
            SidePanel.item(rows, "TV guide (EPG)", "", this::guide);
            SidePanel.item(rows, "Appearance", "", this::appearance);
            SidePanel.item(rows, "Playback", "", this::playback);
            SidePanel.item(rows, "Remote control", "", this::remote);
            SidePanel.item(rows, "Other", "", this::other);
            SidePanel.item(rows, "About", "PowerStreamz " + BuildConfig.VERSION_NAME, () -> new AlertDialog.Builder(host)
                    .setTitle("PowerStreamz " + BuildConfig.VERSION_NAME)
                    .setMessage("Based on ynoTV (AGPL-3.0). Torrent playback uses TorrServer (GPL-3.0). "
                            + "Source: github.com/ps3iptv/ynotv")
                    .setPositiveButton("Close", null).show());
        });
    }

    private void toggle(List<SidePanel.Item> rows, String title, String detail, String name, boolean fallback) {
        boolean on = Prefs.on(host, name, fallback);
        SidePanel.item(rows, title, detail, () -> {
            Prefs.set(host, name, !on);
            host.appearanceChanged();
            panel.refresh();
        }).checked = on;
    }

    private void choice(List<SidePanel.Item> rows, String title, String[] choices, String name, int fallback) {
        int current = Prefs.number(host, name, fallback);
        SidePanel.item(rows, title, choices[current], () -> panel.choose(title, choices, current, value -> {
            Prefs.set(host, name, (int) value);
            host.appearanceChanged();
        }));
    }

    private void general() {
        panel.open("General", rows -> {
            toggle(rows, "Play last channel on app start", "", "lastChannel", false);
            toggle(rows, "Press Back twice to exit", "", "backTwice", false);
            toggle(rows, "Picture-in-picture on Home", "While a channel is playing", "pipOnHome", false);
            String agent = Prefs.text(host, "userAgent");
            SidePanel.item(rows, "User-Agent", agent.isEmpty() ? "Not set (playlist channels only)" : agent,
                    () -> panel.ask("User-Agent", agent, false, value -> {
                        Prefs.set(host, "userAgent", value.replaceAll("[^\\x20-\\x7E]", ""));
                        panel.refresh();
                    }));
        });
    }

    private void playlists() {
        panel.open("Playlists", rows -> {
            for (String[] list : host.playlists()) {
                boolean active = list[0].equals(host.activeSlot());
                SidePanel.item(rows, list[1], active ? "In use" : "Select to switch", () -> {
                    if (active) return;
                    panel.close();
                    host.switchPlaylist(list[0]);
                }).checked = active;
            }
            SidePanel.item(rows, "Add playlist", "Stalker portal, M3U or Xtream", () -> {
                panel.close();
                host.addPlaylist();
            });
            SidePanel.item(rows, "Refresh this playlist", "", () -> {
                panel.close();
                host.refreshPlaylist();
            });
            SidePanel.item(rows, "Rename this playlist", host.playlistName(), () ->
                    panel.ask("Playlist name", host.playlistName(), false, value -> {
                        host.renamePlaylist(value);
                        panel.refresh();
                    }));
            SidePanel.item(rows, "Edit or remove connection", "Portal address, MAC, remove", () -> {
                panel.close();
                host.sourceOptions();
            });
        });
    }

    private void guide() {
        panel.open("TV guide (EPG)", rows -> {
            SidePanel.item(rows, "Update guide now", "", () -> {
                panel.close();
                host.updateGuide();
            });
            SidePanel.item(rows, "Guide source", "Add or change an XMLTV link", () -> {
                panel.close();
                host.sourceOptions();
            });
            int[] hours = {2, 4, 8, 12, 24};
            String[] labels = {"Every 2 hours", "Every 4 hours", "Every 8 hours", "Every 12 hours", "Every 24 hours"};
            choice(rows, "Update interval", labels, "guideInterval", 2);
            int hidden = host.changes().hiddenChannels().size();
            SidePanel.item(rows, "Hidden channels", hidden + " hidden", this::hidden);
        });
    }

    private void hidden() {
        panel.open("Hidden channels (select to show)", rows -> {
            for (java.util.Map.Entry<String, String> entry : host.changes().hiddenChannels().entrySet())
                SidePanel.item(rows, entry.getValue(), "", () -> {
                    host.changes().unhide(entry.getKey());
                    host.rebuild();
                    panel.refresh();
                });
        });
    }

    private void appearance() {
        panel.open("Appearance", rows -> {
            String[] clear = new String[Prefs.TRANSPARENCY.length];
            int current = 0;
            for (int i = 0; i < clear.length; i++) {
                clear[i] = Prefs.TRANSPARENCY[i] + "%";
                if (Prefs.TRANSPARENCY[i] == Prefs.number(host, "transparency", 20)) current = i;
            }
            int at = current;
            SidePanel.item(rows, "Menu and channel bar transparency", clear[at],
                    () -> panel.choose("Transparency", clear, at, value -> {
                        Prefs.set(host, "transparency", Prefs.TRANSPARENCY[value]);
                        host.appearanceChanged();
                    }));
            choice(rows, "Guide text size", Prefs.SIZES, "textSize", 1);
            toggle(rows, "Channel icons", "From your provider", "logos", true);
            toggle(rows, "Live preview in the guide", "", "preview", true);
        });
    }

    private void playback() {
        panel.open("Playback", rows -> {
            choice(rows, "Buffer size", Prefs.BUFFERS, "buffer", 1);
            choice(rows, "Aspect ratio", Prefs.ASPECTS, "aspect", 1);
            choice(rows, "Video decoder", Prefs.DECODERS, "decoder", 0);
        });
    }

    private void remote() {
        panel.open("Remote control", rows -> {
            for (int i = 0; i < Prefs.ACTIONS.length; i++) {
                int action = i;
                int key = Prefs.key(host, i);
                SidePanel.item(rows, Prefs.ACTIONS[i], key == KeyEvent.KEYCODE_UNKNOWN ? "Default"
                        : KeyEvent.keyCodeToString(key).replace("KEYCODE_", ""), () -> assign(action));
            }
            SidePanel.item(rows, "Reset all buttons", "", () -> {
                for (int i = 0; i < Prefs.ACTIONS.length; i++) Prefs.set(host, "key" + i, KeyEvent.KEYCODE_UNKNOWN);
                panel.refresh();
            });
        });
    }

    private void assign(int action) {
        AlertDialog dialog = new AlertDialog.Builder(host).setTitle(Prefs.ACTIONS[action])
                .setMessage("Press a button on your remote.\nUse it while a channel is playing.")
                .setNegativeButton("Cancel", null).create();
        dialog.setOnKeyListener((d, key, event) -> {
            // The arrows, OK and Back keep their normal jobs.
            if (key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN
                    || key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT
                    || key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER) return false;
            if (event.getAction() != KeyEvent.ACTION_UP) return true;
            int previous = Prefs.action(host, key);
            if (previous >= 0) Prefs.set(host, "key" + previous, KeyEvent.KEYCODE_UNKNOWN);
            Prefs.set(host, "key" + action, key);
            dialog.dismiss();
            panel.refresh();
            return true;
        });
        dialog.show();
    }

    private void other() {
        panel.open("Other", rows -> {
            SidePanel.item(rows, "Search channels", "", () -> {
                panel.close();
                host.searchFromGuide();
            });
            SidePanel.item(rows, "Films and series", "Your Stremio add-ons", () -> {
                panel.close();
                host.openOnDemand();
            });
            SidePanel.item(rows, "Sports calendar", "", () -> {
                panel.close();
                host.sportsFromGuide();
            });
            SidePanel.item(rows, "PC accounts", "", () -> {
                panel.close();
                host.desktopAccounts();
            });
        });
    }

    void channel(Channel channel, int group) {
        Catalogue data = host.catalogue();
        String id = data.key(channel);
        panel.open(channel.name, rows -> {
            boolean favorite = host.isFavorite(channel);
            SidePanel.item(rows, favorite ? "Remove from favourites" : "Add to favourites", "", () -> {
                panel.close();
                host.toggleFavorite(channel);
            });
            SidePanel.item(rows, "Rename channel", "", () -> panel.ask("Channel name", channel.name, false, value -> {
                panel.close();
                host.changes().rename(id, value);
                host.rebuild();
            }));
            if (group > Catalogue.HISTORY) {
                SidePanel.item(rows, "Move up", "", () -> reorder(group, channel, -1));
                SidePanel.item(rows, "Move down", "", () -> reorder(group, channel, 1));
            }
            SidePanel.item(rows, "Move to another group", "", () -> panel.open("Move to", groups -> {
                for (int i = Catalogue.HISTORY + 1; i < data.categories.size(); i++) {
                    String name = data.categories.get(i);
                    SidePanel.item(groups, name, "", () -> {
                        panel.close();
                        host.changes().move(id, data.originalGroup(name));
                        host.rebuild();
                    });
                }
            }));
            SidePanel.item(rows, "Hide channel", "Show again in Settings, TV guide", () -> {
                panel.close();
                host.changes().hide(id, channel.name);
                host.rebuild();
            });
            SidePanel.item(rows, "Reset name and group", "", () -> {
                panel.close();
                host.changes().reset(id);
                host.rebuild();
            });
        });
    }

    private void reorder(int group, Channel channel, int step) {
        Catalogue data = host.catalogue();
        List<Channel> members = data.groups.get(group);
        int from = members.indexOf(channel), to = from + step;
        panel.close();
        if (from < 0 || to < 0 || to >= members.size()) return;
        List<String> order = new ArrayList<>();
        for (Channel member : members) order.add(data.key(member));
        java.util.Collections.swap(order, from, to);
        host.changes().order(data.originalGroup(data.categories.get(group)), order);
        host.rebuild();
    }

    void group(int group) {
        if (group <= Catalogue.HISTORY) return;
        Catalogue data = host.catalogue();
        String shown = data.categories.get(group);
        String original = data.originalGroup(shown);
        panel.open(shown, rows -> {
            SidePanel.item(rows, "Rename group", "", () -> panel.ask("Group name", shown, false, value -> {
                panel.close();
                host.changes().renameGroup(original, value);
                host.rebuild();
            }));
            SidePanel.item(rows, "Reset name", original, () -> {
                panel.close();
                host.changes().renameGroup(original, "");
                host.rebuild();
            });
        });
    }
}
