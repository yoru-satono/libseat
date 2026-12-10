package com.libseat.common;

import com.libseat.entity.Notification;
import java.util.*;

/** Versioned notification templates. Unknown historical records remain readable. */
public final class NotificationText {
    private record Template(String title, String body, List<String> arguments) {}
    private static Template template(String id) {
        if (id == null) return null;
        return switch (id) {
            case "RESERVATION_SUCCESS:v1" -> new Template("reservationService.setTitle", "reservationService.setContent", List.of("library", "date", "start", "end", "seat"));
            case "RESERVATION_CANCELLED:v1" -> new Template("reservationService.setTitle2", "reservationService.setContent2", List.of("library", "date", "start", "end", "seat"));
            case "ADMIN_CANCELLED:v1" -> new Template("reservationService.setTitle2", "reservationService.setContent6", List.of());
            case "RENEWAL_SUCCESS:v1" -> new Template("reservationService.setTitle3", "reservationService.setContent3", List.of("library", "date", "seat", "end"));
            case "NO_SHOW_WARNING:v1" -> new Template("reservationService.setTitle4", "reservationService.setContent4", List.of());
            case "ACCOUNT_SUSPENDED:v1" -> new Template("reservationService.setTitle5", "reservationService.setContent5", List.of("until"));
            case "ACCOUNT_LOCKED:v1" -> new Template("authService.setTitle", "authService.setContent", List.of("attempts", "minutes"));
            case "WAITLIST_AVAILABLE:v1" -> new Template("waitlistService.setTitle", "waitlistService.setContent", List.of("seat", "date", "start", "end"));
            default -> null;
        };
    }
    private NotificationText() {}
    public record Prepared(String templateId,Map<String,String> arguments,String title,String content) {}
    private static Prepared prepare(com.libseat.entity.NotificationType type,String preferred,Object... arguments) {
        String id=type.name()+":v1";
        if(type==com.libseat.entity.NotificationType.RESERVATION_CANCELLED && arguments.length==0)id="ADMIN_CANCELLED:v1";
        var t=template(id);
        if(t==null || t.arguments().size()!=arguments.length)throw new IllegalArgumentException("Notification template arguments do not match");
        var values=new LinkedHashMap<String,String>();
        for(int i=0;i<arguments.length;i++)values.put(t.arguments().get(i),String.valueOf(arguments[i]));
        var locale=Messages.language(preferred);
        return new Prepared(id,values,Messages.text(locale,t.title()),body(t,values,locale));
    }
    public static void prepare(Notification n,Object... arguments) {
        var p=prepare(n.getType(),n.getUser().getPreferredLocale(),arguments);
        n.setTemplateId(p.templateId());n.setTemplateArgs(p.arguments());n.setTitle(p.title());n.setContent(p.content());
    }
    public static void prepare(com.libseat.persistence.model.NotificationRow n,com.libseat.persistence.model.UserRow user,Object... arguments) {
        var p=prepare(n.getType(),user.getPreferredLocale(),arguments);
        n.setTemplateId(p.templateId());n.setTemplateArgs(p.arguments());n.setTitle(p.title());n.setContent(p.content());
    }
    private static String body(Template t, Map<String, String> values, Locale locale) {
        String text = Messages.text(locale, t.body());
        if (t.arguments().equals(List.of("until"))) return text + values.get("until");
        return String.format(locale, text, t.arguments().stream().map(k -> t.body().equals("authService.setContent") ? Integer.valueOf(values.get(k)) : values.get(k)).toArray());
    }
    public static String[] render(Notification n) {
        return render(n.getTemplateId(), n.getTemplateArgs(), n.getTitle(), n.getContent());
    }
    public static String[] render(String templateId, Map<String,String> values, String title, String content) {
        var t = template(templateId);
        if (t == null || values == null || t.arguments().stream().anyMatch(k -> values.get(k) == null)) return new String[]{title, content};
        try { return new String[]{Messages.text(t.title()), body(t, values, Messages.currentLocale())}; }
        catch (RuntimeException invalid) { return new String[]{title, content}; }
    }
}
