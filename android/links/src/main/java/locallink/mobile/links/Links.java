package locallink.mobile.links;

import java.io.IOException;
import java.net.IDN;
import java.net.URI;
import java.util.Locale;
import java.util.Optional;

public final class Links {
    private Links() {}

    public static Optional<URI> singleUrl(String text) {
        try {
            String value = text.trim();
            URI uri = URI.create(value);
            if (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme()))
                return Optional.empty();
            String authority = uri.getRawAuthority();
            if (authority == null || authority.contains("@") || authority.endsWith(":")) return Optional.empty();
            if (uri.getHost() == null && !authority.startsWith("[")) {
                int portAt = authority.lastIndexOf(':');
                String host = portAt < 0 ? authority : authority.substring(0, portAt);
                String port = portAt < 0 ? "" : authority.substring(portAt);
                String suffix = value.substring(uri.getScheme().length() + 3 + authority.length());
                uri = URI.create(uri.getScheme() + "://" + IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES) + port + suffix);
            }
            uri = uri.parseServerAuthority();
            if (uri.getHost() != null && uri.getPort() <= 65535 && uri.getPort() != 0) {
                return Optional.of(uri);
            }
        } catch (IllegalArgumentException | java.net.URISyntaxException ignored) {
            // A paragraph or an unsupported URI belongs to the text module.
        }
        return Optional.empty();
    }

}
