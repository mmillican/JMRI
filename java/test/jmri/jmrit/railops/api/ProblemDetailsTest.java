package jmri.jmrit.railops.api;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class ProblemDetailsTest {

    @Test
    public void readsDomainErrors() throws Exception {
        ProblemDetails p = Json.mapper().readValue(
                "{\"code\":\"Railroad.ReportingMarkAlreadyExists\",\"name\":\"A railroad with the specified reporting mark already exists.\"}",
                ProblemDetails.class);

        assertEquals("Railroad.ReportingMarkAlreadyExists", p.code);
        assertEquals("A railroad with the specified reporting mark already exists.", p.describe());
    }

    @Test
    public void problemDetailsWinOverDomainName() throws Exception {
        ProblemDetails p = Json.mapper().readValue(
                "{\"title\":\"Validation failed\",\"name\":\"ignored\",\"errors\":[{\"propertyName\":\"Name\",\"errorMessage\":\"Name is required\"}]}",
                ProblemDetails.class);

        assertEquals("Validation failed (Name: Name is required)", p.describe());
    }
}
