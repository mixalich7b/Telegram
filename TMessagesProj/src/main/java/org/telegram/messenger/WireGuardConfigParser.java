package org.telegram.messenger;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class WireGuardConfigParser {

    private static final String SECTION_INTERFACE = "interface";
    private static final String SECTION_PEER = "peer";
    private static final String[] AMNEZIA_INTERFACE_KEYS = new String[]{
            "jc", "jmin", "jmax",
            "s1", "s2", "s3", "s4",
            "h1", "h2", "h3", "h4",
            "i1", "i2", "i3", "i4", "i5",
            "headerprotectionkey", "contentpaddingaddition", "rekeyaftertime", "rekeytimeout",
            "rejectaftertime", "keepalivetimeout", "maxhandshakeattempts", "randomtrailers", "disablecookies"
    };

    private WireGuardConfigParser() {
    }

    public static WireGuardProfile parse(String configText, String fallbackName) {
        return parse(configText, fallbackName, null);
    }

    public static WireGuardProfile parse(String configText, String fallbackName, TunnelProtocol forcedProtocol) {
        if (configText == null) {
            throw new IllegalArgumentException("WireGuard config is empty");
        }

        WireGuardProfile profile = new WireGuardProfile();
        if (forcedProtocol != null) {
            profile.protocol = forcedProtocol;
        }
        String currentSection = "";
        int interfaceSections = 0;
        int peerSections = 0;
        String persistentKeepalive = null;

        String[] lines = configText.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        for (int i = 0; i < lines.length; i++) {
            String line = stripComment(lines[i]).trim();
            if (line.isEmpty()) {
                continue;
            }

            if (line.startsWith("[") && line.endsWith("]")) {
                currentSection = line.substring(1, line.length() - 1).trim().toLowerCase(Locale.US);
                if (SECTION_INTERFACE.equals(currentSection)) {
                    interfaceSections++;
                } else if (SECTION_PEER.equals(currentSection)) {
                    peerSections++;
                } else {
                    currentSection = "";
                }
                continue;
            }

            int equalsIndex = line.indexOf('=');
            if (equalsIndex <= 0) {
                throw new IllegalArgumentException("invalid WireGuard config line " + (i + 1));
            }
            String key = line.substring(0, equalsIndex).trim().toLowerCase(Locale.US);
            String value = line.substring(equalsIndex + 1).trim();

            if (SECTION_INTERFACE.equals(currentSection)) {
                if ("persistentkeepalive".equals(key)) {
                    throw new IllegalArgumentException("PersistentKeepalive must be in Peer section");
                }
                if (isAmneziaInterfaceKey(key)) {
                    markAmneziaWG(profile, forcedProtocol);
                }
                applyInterfaceValue(profile, key, value);
            } else if (SECTION_PEER.equals(currentSection)) {
                if (isAmneziaInterfaceKey(key)) {
                    throw new IllegalArgumentException("AmneziaWG keys must be in Interface section");
                }
                if ("persistentkeepalive".equals(key)) {
                    persistentKeepalive = value;
                } else {
                    applyPeerValue(profile, key, value);
                }
            }
        }

        if (interfaceSections != 1) {
            throw new IllegalArgumentException("WireGuard config must contain exactly one Interface section");
        }
        if (peerSections != 1) {
            throw new IllegalArgumentException("WireGuard config must contain exactly one Peer section");
        }
        if (persistentKeepalive != null) {
            if (persistentKeepalive.indexOf('-') > 0) {
                markAmneziaWG(profile, forcedProtocol);
            }
            profile.setPersistentKeepalive(persistentKeepalive);
        }

        profile.name = normalizeName(fallbackName, profile.peerEndpoint, profile.protocol);
        profile.normalize();
        String validationError = profile.validate();
        if (validationError != null) {
            throw new IllegalArgumentException(validationError);
        }
        return profile;
    }

    public static String[] parseList(String value) {
        if (value == null || value.trim().isEmpty()) {
            return new String[0];
        }
        String[] parts = value.split(",");
        List<String> values = new ArrayList<>();
        for (String part : parts) {
            part = part.trim();
            if (!part.isEmpty()) {
                values.add(part);
            }
        }
        return values.toArray(new String[0]);
    }

    private static void applyInterfaceValue(WireGuardProfile profile, String key, String value) {
        switch (key) {
            case "privatekey":
                profile.privateKey = value;
                break;
            case "address":
                profile.localAddresses = parseList(value);
                break;
            case "dns":
                profile.dnsServers = parseList(value);
                break;
            case "mtu":
                profile.mtu = parsePositiveInt(value, "invalid WireGuard MTU");
                break;
            case "jc":
                profile.amneziaJc = parsePositiveInt(value, "invalid AmneziaWG Jc");
                break;
            case "jmin":
                profile.amneziaJmin = parsePositiveInt(value, "invalid AmneziaWG Jmin");
                break;
            case "jmax":
                profile.amneziaJmax = parsePositiveInt(value, "invalid AmneziaWG Jmax");
                break;
            case "s1":
                profile.amneziaS1 = parsePositiveInt(value, "invalid AmneziaWG S1");
                break;
            case "s2":
                profile.amneziaS2 = parsePositiveInt(value, "invalid AmneziaWG S2");
                break;
            case "s3":
                profile.amneziaS3 = parsePositiveInt(value, "invalid AmneziaWG S3");
                break;
            case "s4":
                profile.amneziaS4 = parsePositiveInt(value, "invalid AmneziaWG S4");
                break;
            case "h1":
                profile.amneziaH1 = value;
                break;
            case "h2":
                profile.amneziaH2 = value;
                break;
            case "h3":
                profile.amneziaH3 = value;
                break;
            case "h4":
                profile.amneziaH4 = value;
                break;
            case "i1":
                profile.amneziaI1 = value;
                break;
            case "i2":
                profile.amneziaI2 = value;
                break;
            case "i3":
                profile.amneziaI3 = value;
                break;
            case "i4":
                profile.amneziaI4 = value;
                break;
            case "i5":
                profile.amneziaI5 = value;
                break;
            case "headerprotectionkey":
                profile.amneziaHeaderProtectionKey = value;
                break;
            case "contentpaddingaddition":
                profile.amneziaContentPaddingAddition = value;
                break;
            case "rekeyaftertime":
                profile.amneziaRekeyAfterTime = value;
                break;
            case "rekeytimeout":
                profile.amneziaRekeyTimeout = value;
                break;
            case "rejectaftertime":
                profile.amneziaRejectAfterTime = value;
                break;
            case "keepalivetimeout":
                profile.amneziaKeepaliveTimeout = value;
                break;
            case "maxhandshakeattempts":
                profile.amneziaMaxHandshakeAttempts = value;
                break;
            case "randomtrailers":
                profile.amneziaRandomTrailers = value;
                break;
            case "disablecookies":
                profile.amneziaDisableCookies = value;
                break;
        }
    }

    private static void markAmneziaWG(WireGuardProfile profile, TunnelProtocol forcedProtocol) {
        if (forcedProtocol == TunnelProtocol.WIREGUARD) {
            throw new IllegalArgumentException("AmneziaWG keys are not valid for WireGuard profiles");
        }
        profile.protocol = TunnelProtocol.AMNEZIA_WG;
    }

    private static void applyPeerValue(WireGuardProfile profile, String key, String value) {
        switch (key) {
            case "publickey":
                profile.peerPublicKey = value;
                break;
            case "presharedkey":
                profile.presharedKey = value;
                break;
            case "allowedips":
                profile.allowedIps = parseList(value);
                break;
            case "endpoint":
                profile.peerEndpoint = value;
                break;
        }
    }

    private static int parsePositiveInt(String value, String error) {
        try {
            int parsed = Integer.parseInt(value.trim());
            if (parsed < 0) {
                throw new NumberFormatException();
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(error);
        }
    }

    private static String stripComment(String line) {
        boolean inQuote = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                inQuote = !inQuote;
            } else if (!inQuote && (ch == '#' || ch == ';')) {
                return line.substring(0, i);
            }
        }
        return line;
    }

    private static boolean isAmneziaInterfaceKey(String key) {
        for (String candidate : AMNEZIA_INTERFACE_KEYS) {
            if (candidate.equals(key)) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeName(String fallbackName, String endpoint, TunnelProtocol protocol) {
        if (fallbackName != null) {
            fallbackName = fallbackName.trim();
            if (!fallbackName.isEmpty()) {
                if (fallbackName.endsWith(".conf") && fallbackName.length() > ".conf".length()) {
                    return fallbackName.substring(0, fallbackName.length() - ".conf".length());
                }
                return fallbackName;
            }
        }
        if (endpoint != null && !endpoint.trim().isEmpty()) {
            return endpoint.trim();
        }
        return protocol == TunnelProtocol.AMNEZIA_WG ? "AmneziaWG" : "WireGuard";
    }
}
