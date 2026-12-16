package lk.dolu.docsubmit.controller;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The optional accessionNumbers / studyInstanceUids fields on POST /document/submit. */
@SpringBootTest
@AutoConfigureMockMvc
class StudyLinkValidationTest {

    @Autowired
    private MockMvc mockMvc;

    private static String body(String extra) {
        return "{\"patientPhn\":\"1\",\"authorName\":\"A\",\"facilityName\":\"F\",\"encounterId\":\"E\","
                + "\"contentType\":\"text/plain\",\"contentBase64\":\"aGVsbG8=\"" + extra + "}";
    }

    private ResultActions submit(String extra) throws Exception {
        return mockMvc.perform(post("/document/submit")
                .with(jwt().authorities(() -> "SCOPE_docsubmit:write"))
                .contentType(MediaType.APPLICATION_JSON).content(body(extra)));
    }

    @Test
    void withoutTheFields_isAcceptedAsBefore() throws Exception {
        submit("").andExpect(status().isOk());
    }

    @Test
    void validLists_areAccepted() throws Exception {
        submit(",\"accessionNumbers\":[\"CR2612090001\",\"CR2612090002\"],"
                + "\"studyInstanceUids\":[\"1.2.826.0.1.3680043.2.1125.1.1234\",\"1.2.826.0.1.3680043.2.1125.1.1235\"]")
                .andExpect(status().isOk());
    }

    @Test
    void emptyLists_areAccepted() throws Exception {
        submit(",\"accessionNumbers\":[],\"studyInstanceUids\":[]").andExpect(status().isOk());
    }

    @Test
    void uidWithLetters_is400() throws Exception {
        submit(",\"studyInstanceUids\":[\"1.2.abc\"]").andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("dotted-numeric")));
    }

    @Test
    void uidWithLeadingZero_is400() throws Exception {
        submit(",\"studyInstanceUids\":[\"1.02.3\"]").andExpect(status().isBadRequest());
    }

    @Test
    void uidLongerThan64_is400() throws Exception {
        String longUid = "1." + "2".repeat(70);
        submit(",\"studyInstanceUids\":[\"" + longUid + "\"]").andExpect(status().isBadRequest());
    }

    @Test
    void accessionLongerThan16_is400() throws Exception {
        submit(",\"accessionNumbers\":[\"12345678901234567\"]").andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("1 to 16")));
    }

    @Test
    void accessionWithBackslash_is400() throws Exception {
        submit(",\"accessionNumbers\":[\"AB\\\\CD\"]").andExpect(status().isBadRequest());
    }

    @Test
    void emptyAccession_is400() throws Exception {
        submit(",\"accessionNumbers\":[\"\"]").andExpect(status().isBadRequest());
    }

    @Test
    void duplicates_are400() throws Exception {
        submit(",\"studyInstanceUids\":[\"1.2.3\",\"1.2.3\"]").andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("duplicates")));
    }

    @Test
    void nullEntry_is400() throws Exception {
        submit(",\"accessionNumbers\":[null]").andExpect(status().isBadRequest());
    }

    @Test
    void moreThan20_is400() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 21; i++) sb.append(i > 1 ? "," : "").append("\"1.2.").append(i).append("\"");
        submit(",\"studyInstanceUids\":[" + sb + "]").andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("at most 20")));
    }
}
