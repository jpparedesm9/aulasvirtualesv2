package cloud.aulasvirtuales.lms.shared.mail;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Plantilla común de los correos: a partir de un contenido estructurado (título, párrafos, datos, botón, notas y pie) produce
 * a la vez la versión HTML (tablas y estilos en línea, que es lo que respetan los clientes de correo) y la de texto plano,
 * para que ambas digan lo mismo. Todo el texto se escapa: los parámetros (nombres, títulos de temas…) nunca se interpretan
 * como HTML. Las URL de los párrafos se convierten en enlaces y el botón solo admite {@code http(s)}.
 */
public final class EmailLayout {

    private static final String INK = "#1f1f1d";
    private static final String TEXT = "#3d3d3a";
    private static final String MUTED = "#76746d";
    private static final String LINE = "#e7e5df";
    private static final String CANVAS = "#f4f3ef";
    private static final String PANEL = "#f8f7f4";
    private static final String SANS = "-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif";
    private static final String SERIF = "Georgia,'Times New Roman',serif";

    private static final Pattern URL = Pattern.compile("https?://[^\\s<>\"]+");
    private static final Pattern TRAILING = Pattern.compile("[.,;:!?)»”']+$");

    private record Detail(String label, String value) { }

    private final String brand;
    private String lang = "es";
    private String preheader = "";
    private String heading;
    private final List<String> paragraphs = new ArrayList<>();
    private final List<Detail> details = new ArrayList<>();
    private String actionLabel;
    private String actionUrl;
    private String actionFallback;
    private final List<String> notes = new ArrayList<>();
    private final List<String> footer = new ArrayList<>();

    private EmailLayout(String brand) {
        this.brand = brand;
    }

    /** @param brand nombre que encabeza el correo (la institución, o «Aulas Virtuales» fuera de un tenant) */
    public static EmailLayout of(String brand) {
        return new EmailLayout(brand);
    }

    public EmailLayout lang(String lang) {
        if (lang != null && lang.matches("[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*")) this.lang = lang;
        return this;
    }

    /** Resumen que muestran las bandejas de entrada junto al asunto; no se ve en el cuerpo. */
    public EmailLayout preheader(String text) {
        this.preheader = text == null ? "" : text;
        return this;
    }

    public EmailLayout heading(String text) {
        this.heading = text;
        return this;
    }

    /** Uno o varios párrafos separados por una línea en blanco; un salto simple se respeta dentro del párrafo. */
    public EmailLayout text(String text) {
        for (String p : text.strip().split("\\n\\s*\\n")) {
            if (!p.isBlank()) paragraphs.add(p.strip());
        }
        return this;
    }

    /** Dato en forma «etiqueta: valor» (usuario, correo…), mostrado en un recuadro. */
    public EmailLayout detail(String label, String value) {
        details.add(new Detail(label, value == null ? "" : value));
        return this;
    }

    /**
     * Botón de acción; {@code fallback} es la frase que precede al enlace en claro (por si el botón no se puede pulsar). Una
     * URL que no sea {@code http(s)} se ignora.
     */
    public EmailLayout action(String label, String url, String fallback) {
        if (url != null && url.matches("(?i)https?://\\S+")) {
            this.actionLabel = label;
            this.actionUrl = url;
            this.actionFallback = fallback;
        }
        return this;
    }

    /** Texto secundario tras el botón (caducidad del enlace, «si no fue usted…»). */
    public EmailLayout note(String text) {
        for (String p : text.strip().split("\\n\\s*\\n")) {
            if (!p.isBlank()) notes.add(p.strip());
        }
        return this;
    }

    /** Línea del pie, fuera de la tarjeta (motivo del envío, enlace a las preferencias). */
    public EmailLayout footer(String text) {
        if (text != null && !text.isBlank()) footer.add(text.strip());
        return this;
    }

    /** Construye el mensaje con sus dos versiones; el asunto se limpia de caracteres de control (CR/LF). */
    public EmailMessage build(String to, String subject) {
        String cleanSubject = subject.replaceAll("\\p{Cntrl}+", " ").strip();
        return new EmailMessage(to, cleanSubject, text(), html(cleanSubject));
    }

    String text() {
        List<String> blocks = new ArrayList<>(paragraphs);
        if (!details.isEmpty()) {
            StringBuilder b = new StringBuilder();
            for (Detail d : details) {
                if (!b.isEmpty()) b.append('\n');
                b.append(d.label()).append(": ").append(d.value());
            }
            blocks.add(b.toString());
        }
        if (actionUrl != null) blocks.add(actionLabel + ":\n" + actionUrl);
        blocks.addAll(notes);
        if (!footer.isEmpty()) blocks.add("—\n" + String.join("\n", footer));
        return String.join("\n\n", blocks);
    }

    String html(String title) {
        StringBuilder h = new StringBuilder(4096);
        h.append("<!DOCTYPE html><html lang=\"").append(lang).append("\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
                .append("<meta name=\"color-scheme\" content=\"light\"><meta name=\"supported-color-schemes\" content=\"light\">")
                .append("<title>").append(escape(title)).append("</title>")
                // Solo ajusta márgenes en pantallas estrechas; los clientes que ignoran <style> usan los estilos en línea
                .append("<style>@media only screen and (max-width:480px){.av-outer{padding:20px 10px !important}")
                .append(".av-card{padding:28px 22px 24px !important}.av-h1{font-size:21px !important}}</style></head>")
                .append("<body style=\"margin:0;padding:0;background:").append(CANVAS).append(";\">");
        // Preheader: oculto en el cuerpo; los espacios de relleno evitan que la bandeja muestre a continuación el resto del texto
        h.append("<div style=\"display:none;max-height:0;overflow:hidden;mso-hide:all;font-size:1px;line-height:1px;color:")
                .append(CANVAS).append(";opacity:0;\">").append(escape(preheader)).append("&#8199;&#847;".repeat(40)).append("</div>");
        h.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" style=\"background:")
                .append(CANVAS).append(";\"><tr><td class=\"av-outer\" align=\"center\" style=\"padding:32px 16px;\">")
                .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" style=\"max-width:560px;\">");

        // Marca
        h.append("<tr><td align=\"center\" style=\"padding:0 0 20px;font-family:").append(SERIF)
                .append(";font-size:20px;line-height:1.3;color:").append(INK).append(";letter-spacing:0.2px;\">")
                .append(escape(brand)).append("</td></tr>");

        // Tarjeta
        h.append("<tr><td class=\"av-card\" style=\"background:#ffffff;border:1px solid ").append(LINE)
                .append(";border-top:4px solid ").append(INK).append(";border-radius:12px;padding:36px 36px 32px;\">");
        if (heading != null && !heading.isBlank()) {
            h.append("<h1 class=\"av-h1\" style=\"margin:0 0 20px;font-family:").append(SERIF).append(";font-size:24px;line-height:1.3;font-weight:normal;color:")
                    .append(INK).append(";\">").append(escape(heading)).append("</h1>");
        }
        for (String p : paragraphs) {
            h.append("<p style=\"margin:0 0 16px;font-family:").append(SANS).append(";font-size:15px;line-height:1.6;color:")
                    .append(TEXT).append(";\">").append(rich(p)).append("</p>");
        }
        if (!details.isEmpty()) {
            h.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" style=\"margin:8px 0 20px;background:")
                    .append(PANEL).append(";border:1px solid ").append(LINE).append(";border-radius:8px;\">");
            for (Detail d : details) {
                h.append("<tr><td style=\"padding:10px 16px;font-family:").append(SANS).append(";font-size:13px;color:").append(MUTED)
                        .append(";width:35%;vertical-align:top;\">").append(escape(d.label()))
                        .append("</td><td style=\"padding:10px 16px;font-family:").append(SANS).append(";font-size:14px;font-weight:600;color:")
                        .append(INK).append(";word-break:break-all;\">").append(escape(d.value())).append("</td></tr>");
            }
            h.append("</table>");
        }
        if (actionUrl != null) {
            String href = escape(actionUrl);
            h.append("<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" style=\"margin:12px 0 24px;\"><tr>")
                    .append("<td align=\"center\" bgcolor=\"").append(INK).append("\" style=\"border-radius:8px;\">")
                    .append("<a href=\"").append(href).append("\" target=\"_blank\" style=\"display:inline-block;padding:13px 26px;font-family:")
                    .append(SANS).append(";font-size:15px;font-weight:600;color:#ffffff;text-decoration:none;border-radius:8px;\">")
                    .append(escape(actionLabel)).append("</a></td></tr></table>");
        }
        for (String n : notes) {
            h.append("<p style=\"margin:0 0 12px;font-family:").append(SANS).append(";font-size:13px;line-height:1.6;color:")
                    .append(MUTED).append(";\">").append(rich(n)).append("</p>");
        }
        if (actionUrl != null && actionFallback != null) {
            String href = escape(actionUrl);
            h.append("<p style=\"margin:20px 0 0;padding-top:16px;border-top:1px solid ").append(LINE).append(";font-family:").append(SANS)
                    .append(";font-size:12px;line-height:1.6;color:").append(MUTED).append(";\">").append(escape(actionFallback))
                    .append("<br><a href=\"").append(href).append("\" target=\"_blank\" style=\"color:").append(TEXT)
                    .append(";word-break:break-all;\">").append(href).append("</a></p>");
        }
        h.append("</td></tr>");

        // Pie
        if (!footer.isEmpty()) {
            h.append("<tr><td align=\"center\" style=\"padding:20px 24px 0;font-family:").append(SANS)
                    .append(";font-size:12px;line-height:1.6;color:").append(MUTED).append(";word-break:break-word;\">");
            for (int i = 0; i < footer.size(); i++) {
                if (i > 0) h.append("<br>");
                h.append(rich(footer.get(i)));
            }
            h.append("</td></tr>");
        }
        h.append("</table></td></tr></table></body></html>");
        return h.toString();
    }

    /** Escapa el texto, convierte las URL en enlaces y los saltos de línea en {@code <br>}. */
    private static String rich(String text) {
        StringBuilder out = new StringBuilder();
        Matcher m = URL.matcher(text);
        int last = 0;
        while (m.find()) {
            String url = m.group();
            Matcher t = TRAILING.matcher(url);
            String tail = t.find() ? t.group() : "";
            url = url.substring(0, url.length() - tail.length());
            out.append(escape(text.substring(last, m.start())));
            out.append("<a href=\"").append(escape(url)).append("\" target=\"_blank\" style=\"color:").append(INK)
                    .append(";text-decoration:underline;\">").append(escape(url)).append("</a>").append(escape(tail));
            last = m.end();
        }
        out.append(escape(text.substring(last)));
        return out.toString().replace("\n", "<br>");
    }

    static String escape(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> b.append("&amp;");
                case '<' -> b.append("&lt;");
                case '>' -> b.append("&gt;");
                case '"' -> b.append("&quot;");
                case '\'' -> b.append("&#39;");
                default -> b.append(c);
            }
        }
        return b.toString();
    }
}
