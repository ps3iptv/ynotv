package pt.ynotv.tv;

/** A source entry. The provider command is data, never a shell command. */
public final class Channel {
    public final String name;
    public final String url;
    public final String group;
    public final String logo;
    public final String tvgId;
    public final String userAgent;
    public final String referer;
    public final boolean directHls;
    final String portalId;
    final String command;
    final boolean needsLink;

    public Channel(String name, String url, String group, String logo, String tvgId,
                   String userAgent, String referer) {
        this(name, url, group, logo, tvgId, userAgent, referer, false);
    }

    Channel(String name, String url, String group, String logo, String tvgId,
            String userAgent, String referer, boolean directHls) {
        this(name, url, group, logo, tvgId, userAgent, referer, directHls, "", "", false);
    }

    static Channel portal(String id, String name, String group, String logo, String tvgId,
                          String command, boolean needsLink) {
        if (id.isEmpty() || command.isEmpty()) throw new IllegalArgumentException("Incomplete portal channel.");
        return new Channel(name, "", group, logo, tvgId, "", "", false, id, command, needsLink);
    }

    private Channel(String name, String url, String group, String logo, String tvgId,
                    String userAgent, String referer, boolean directHls,
                    String portalId, String command, boolean needsLink) {
        this.directHls = directHls;
        this.name = value(name);
        this.url = value(url);
        this.group = value(group);
        this.logo = value(logo);
        this.tvgId = value(tvgId);
        this.userAgent = value(userAgent);
        this.referer = value(referer);
        this.portalId = portalId;
        this.command = command;
        this.needsLink = needsLink;
    }

    Channel with(String newName, String newGroup) {
        return new Channel(newName, url, newGroup, logo, tvgId, userAgent, referer, directHls,
                portalId, command, needsLink);
    }

    boolean isPortal() { return !portalId.isEmpty(); }

    private static String value(String text) {
        return text == null ? "" : text;
    }
}
