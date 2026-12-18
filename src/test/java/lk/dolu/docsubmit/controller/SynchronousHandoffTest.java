package lk.dolu.docsubmit.controller;

import lk.dolu.docsubmit.dto.DocumentSubmissionRequest;
import lk.dolu.docsubmit.repositoryclient.DocumentRepositoryClient;
import lk.dolu.docsubmit.repositoryclient.DocumentRepositorySubmissionException;
import lk.dolu.docsubmit.repository.DocumentSubmissionRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Full-scope case B5-US-11-NEG: a submission must not be answered "success" when the Document Repository
 * did not take the document. Also: the facility code travels on to the Repository.
 */
@SpringBootTest(properties = {"handoff.synchronous=true", "adapter.facility-code=HIN-DEFAULT"})
@AutoConfigureMockMvc
class SynchronousHandoffTest {

    @Autowired MockMvc mockMvc;
    @Autowired DocumentSubmissionRepository rows;
    @MockBean DocumentRepositoryClient repositoryClient;

    private ResultActions submit(String extra) throws Exception {
        String body = "{\"patientPhn\":\"9900000099\",\"authorName\":\"A\",\"facilityName\":\"Demo General Hospital\","
                + "\"encounterId\":\"E\",\"contentType\":\"application/pdf\",\"contentBase64\":\"aGVsbG8=\"" + extra + "}";
        return mockMvc.perform(post("/document/submit").with(jwt().authorities(() -> "SCOPE_docsubmit:write"))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test void repositoryTookIt_isSuccess() throws Exception {
        submit("").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("success"))
                .andExpect(jsonPath("$.message").value(containsString("stored")));
    }

    @Test void repositoryUnreachable_is503_notAFalseSuccess() throws Exception {
        doThrow(new DocumentRepositorySubmissionException("Could not reach Central Document Repository"))
                .when(repositoryClient).submit(anyString(), any());
        submit("").andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value(containsString("nothing was stored")));
        var latest = rows.findAllByOrderByReceivedAtDesc().get(0);
        assertEquals("error", latest.getStatus());
        assertEquals("failed", latest.getHandoffStatus());
    }

    @Test void repositoryServerError_is503() throws Exception {
        doThrow(new DocumentRepositorySubmissionException("500 from repository", 500, null))
                .when(repositoryClient).submit(anyString(), any());
        submit("").andExpect(status().isServiceUnavailable());
    }

    @Test void repositoryRejects_is422() throws Exception {
        doThrow(new DocumentRepositorySubmissionException("409 masterIdentifier already exists", 409, null))
                .when(repositoryClient).submit(anyString(), any());
        submit("").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.message").value(containsString("masterIdentifier")));
    }

    @Test void afterRecovery_theSameDocumentIsAccepted() throws Exception {
        doThrow(new DocumentRepositorySubmissionException("down")).when(repositoryClient).submit(anyString(), any());
        submit("").andExpect(status().isServiceUnavailable());
        org.mockito.Mockito.reset(repositoryClient);
        submit("").andExpect(status().isOk());
    }

    @Test void facilityCodeFromTheRequestIsForwarded_andTheConfiguredDefaultFillsIn() throws Exception {
        ArgumentCaptor<DocumentSubmissionRequest> cap = ArgumentCaptor.forClass(DocumentSubmissionRequest.class);
        submit(",\"facilityCode\":\"HIN-0001\"").andExpect(status().isOk());
        submit("").andExpect(status().isOk());
        verify(repositoryClient, org.mockito.Mockito.atLeast(2)).submit(anyString(), cap.capture());
        var all = cap.getAllValues();
        assertEquals("HIN-0001", all.get(all.size() - 2).getFacilityCode());
        assertEquals("HIN-DEFAULT", all.get(all.size() - 1).getFacilityCode());
    }

    @Test void badFacilityCodeIsRejected() throws Exception {
        submit(",\"facilityCode\":\"bad code!\"").andExpect(status().isBadRequest());
        assertTrue(true);
    }
}
