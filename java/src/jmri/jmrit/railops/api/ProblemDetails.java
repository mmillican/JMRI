package jmri.jmrit.railops.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * RFC 7807 problem details as the API returns them.
 * <p>
 * Validation failures carry {@code errors}. The API's exception middleware sends
 * FluentValidation failures (an array of objects with {@code propertyName} and
 * {@code errorMessage}); ASP.NET's own model validation sends a map of field
 * name to messages. Both are kept as raw JSON and flattened by {@link #describe()}.
 * <p>
 * Some older endpoints (the lookup creates) return a domain error instead:
 * {@code {"code": "Railroad.ReportingMarkAlreadyExists", "name": "A railroad with ..."}}.
 * Those land in {@link #code} and {@link #name}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@SuppressFBWarnings(value = {"UWF_UNWRITTEN_PUBLIC_OR_PROTECTED_FIELD", "URF_UNREAD_PUBLIC_OR_PROTECTED_FIELD"},
        justification = "Populated by Jackson")
public class ProblemDetails {
    public String type;
    public String title;
    public Integer status;
    public String detail;
    public String instance;
    public JsonNode errors;
    /** Domain error code, from endpoints that return an error rather than problem details. */
    public String code;
    /** Domain error message that goes with {@link #code}. */
    public String name;

    /**
     * @return title, detail and any validation messages joined for display, or null when empty
     */
    public String describe() {
        StringBuilder sb = new StringBuilder();
        if (title != null && !title.isEmpty()) {
            sb.append(title);
        }
        if (detail != null && !detail.isEmpty()) {
            sb.append(sb.length() > 0 ? ": " : "").append(detail);
        }
        if (sb.length() == 0 && name != null && !name.isEmpty()) {
            sb.append(name);
        }
        List<String> messages = errorMessages();
        if (!messages.isEmpty()) {
            String joined = String.join("; ", messages);
            sb.append(sb.length() > 0 ? " (" + joined + ")" : joined);
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    /**
     * @return each validation error as "field: message"
     */
    public List<String> errorMessages() {
        List<String> messages = new ArrayList<>();
        if (errors == null) {
            return messages;
        }
        if (errors.isArray()) {
            for (JsonNode e : errors) {
                String field = e.path("propertyName").asText("");
                String message = e.path("errorMessage").asText(e.toString());
                messages.add(field.isEmpty() ? message : field + ": " + message);
            }
        } else if (errors.isObject()) {
            // fieldNames, not properties(): JMRI 5.16 ships Jackson 2.13, which lacks properties()
            for (Iterator<String> names = errors.fieldNames(); names.hasNext();) {
                String name = names.next();
                JsonNode value = errors.get(name);
                List<String> texts = new ArrayList<>();
                if (value.isArray()) {
                    value.forEach(t -> texts.add(t.asText()));
                } else {
                    texts.add(value.asText());
                }
                messages.add(name + ": " + String.join(", ", texts));
            }
        }
        return messages;
    }
}
