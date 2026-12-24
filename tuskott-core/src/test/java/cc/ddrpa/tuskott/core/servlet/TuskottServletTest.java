package cc.ddrpa.tuskott.core.servlet;

import cc.ddrpa.tuskott.core.TuskottProcessor;
import cc.ddrpa.tuskott.core.config.TuskottConfig;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.mockito.Mockito.*;

class TuskottServletTest {

    private TuskottProcessor processor;
    private HttpServletRequest request;
    private HttpServletResponse response;

    @BeforeEach
    void setUp() {
        processor = mock(TuskottProcessor.class);
        request = mock(HttpServletRequest.class);
        response = mock(HttpServletResponse.class);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "/")
    void collectionOptionsDispatchesToProcessor(String pathInfo) throws Exception {
        TuskottServlet servlet = new TuskottServlet(processor, new TuskottConfig.Extension());
        when(request.getMethod()).thenReturn("OPTIONS");
        when(request.getPathInfo()).thenReturn(pathInfo);

        servlet.service(request, response);

        verify(processor).options(request, response);
        verifyNoMoreInteractions(processor);
    }

    @Test
    void collectionPostDispatchesWhenCreationEnabled() throws Exception {
        TuskottServlet servlet = new TuskottServlet(processor, new TuskottConfig.Extension());
        when(request.getMethod()).thenReturn("POST");
        when(request.getPathInfo()).thenReturn(null);

        servlet.service(request, response);

        verify(processor).create(request, response);
        verifyNoMoreInteractions(processor);
    }

    @Test
    void collectionPostReturns405WhenCreationDisabled() throws Exception {
        TuskottConfig.Extension extension = new TuskottConfig.Extension();
        extension.setEnableCreation(false);
        TuskottServlet servlet = new TuskottServlet(processor, extension);
        when(request.getMethod()).thenReturn("POST");
        when(request.getPathInfo()).thenReturn(null);

        servlet.service(request, response);

        verifyNoInteractions(processor);
        verify(response).setHeader("Allow", "OPTIONS");
        verify(response).setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
    }

    @Test
    void collectionUnsupportedMethodReturns405() throws Exception {
        TuskottServlet servlet = new TuskottServlet(processor, new TuskottConfig.Extension());
        when(request.getMethod()).thenReturn("GET");
        when(request.getPathInfo()).thenReturn(null);

        servlet.service(request, response);

        verifyNoInteractions(processor);
        verify(response).setHeader("Allow", "OPTIONS, POST");
        verify(response).setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
    }

    @Test
    void resourceHeadDispatchesWithResourceId() throws Exception {
        TuskottServlet servlet = new TuskottServlet(processor, new TuskottConfig.Extension());
        when(request.getMethod()).thenReturn("HEAD");
        when(request.getPathInfo()).thenReturn("/abc123");

        servlet.service(request, response);

        verify(processor).head("abc123", request, response);
        verifyNoMoreInteractions(processor);
    }

    @Test
    void resourcePatchDispatchesWithResourceId() throws Exception {
        TuskottServlet servlet = new TuskottServlet(processor, new TuskottConfig.Extension());
        when(request.getMethod()).thenReturn("PATCH");
        when(request.getPathInfo()).thenReturn("/abc123");

        servlet.service(request, response);

        verify(processor).patch("abc123", request, response);
        verifyNoMoreInteractions(processor);
    }

    @Test
    void resourceDeleteDispatchesWhenTerminationEnabled() throws Exception {
        TuskottServlet servlet = new TuskottServlet(processor, new TuskottConfig.Extension());
        when(request.getMethod()).thenReturn("DELETE");
        when(request.getPathInfo()).thenReturn("/abc123");

        servlet.service(request, response);

        verify(processor).termination("abc123", request, response);
        verifyNoMoreInteractions(processor);
    }

    @Test
    void resourceDeleteReturns405WhenTerminationDisabled() throws Exception {
        TuskottConfig.Extension extension = new TuskottConfig.Extension();
        extension.setEnableTermination(false);
        TuskottServlet servlet = new TuskottServlet(processor, extension);
        when(request.getMethod()).thenReturn("DELETE");
        when(request.getPathInfo()).thenReturn("/abc123");

        servlet.service(request, response);

        verifyNoInteractions(processor);
        verify(response).setHeader("Allow", "HEAD, PATCH");
        verify(response).setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
    }

    @Test
    void resourceUnsupportedMethodReturns405() throws Exception {
        TuskottServlet servlet = new TuskottServlet(processor, new TuskottConfig.Extension());
        when(request.getMethod()).thenReturn("POST");
        when(request.getPathInfo()).thenReturn("/abc123");

        servlet.service(request, response);

        verifyNoInteractions(processor);
        verify(response).setHeader("Allow", "HEAD, PATCH, DELETE");
        verify(response).setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/abc123/extra", "/abc123/", "//abc123", "/..", "/.", "/..\\secret", "/a\\b"})
    void invalidOrNestedResourcePathReturns404(String pathInfo) throws Exception {
        TuskottServlet servlet = new TuskottServlet(processor, new TuskottConfig.Extension());
        when(request.getMethod()).thenReturn("HEAD");
        when(request.getPathInfo()).thenReturn(pathInfo);

        servlet.service(request, response);

        verifyNoInteractions(processor);
        verify(response).setStatus(HttpServletResponse.SC_NOT_FOUND);
    }
}
