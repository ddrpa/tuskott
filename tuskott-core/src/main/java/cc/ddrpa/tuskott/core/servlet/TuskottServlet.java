package cc.ddrpa.tuskott.core.servlet;

import cc.ddrpa.tuskott.core.TuskottProcessor;
import cc.ddrpa.tuskott.core.config.TuskottConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.util.Locale;

/**
 * Standard Jakarta Servlet that dispatches TUS resumable upload HTTP requests to {@link TuskottProcessor}.
 */
public class TuskottServlet extends HttpServlet {

    private static final long serialVersionUID = 1L;

    private final transient TuskottProcessor tuskottProcessor;
    private final transient TuskottConfig.Extension extension;
    private final String collectionAllowHeader;
    private final String resourceAllowHeader;

    /**
     * Create a new {@code TuskottServlet}.
     *
     * @param tuskottProcessor the TUS request processor
     * @param extension        the enabled TUS protocol extension flags
     */
    public TuskottServlet(TuskottProcessor tuskottProcessor, TuskottConfig.Extension extension) {
        this.tuskottProcessor = tuskottProcessor;
        this.extension = extension;
        this.collectionAllowHeader = extension.isEnableCreation() ? "OPTIONS, POST" : "OPTIONS";
        this.resourceAllowHeader = extension.isEnableTermination() ? "HEAD, PATCH, DELETE" : "HEAD, PATCH";
    }

    @Override
    protected void service(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        String method = request.getMethod();
        if (method == null) {
            response.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        String normalizedMethod = method.toUpperCase(Locale.ROOT);
        String pathInfo = request.getPathInfo();

        if (pathInfo == null || pathInfo.isEmpty() || "/".equals(pathInfo)) {
            handleCollectionEndpoint(normalizedMethod, request, response);
            return;
        }

        String resourceId = pathInfo.startsWith("/") ? pathInfo.substring(1) : pathInfo;
        if (resourceId.isEmpty()
                || resourceId.contains("/")
                || resourceId.contains("\\")
                || ".".equals(resourceId)
                || "..".equals(resourceId)) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            return;
        }

        handleResourceEndpoint(normalizedMethod, resourceId, request, response);
    }

    private void handleCollectionEndpoint(String method, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        switch (method) {
            case "OPTIONS" -> tuskottProcessor.options(request, response);
            case "POST" -> {
                if (extension.isEnableCreation()) {
                    tuskottProcessor.create(request, response);
                } else {
                    sendMethodNotAllowed(response, collectionAllowHeader);
                }
            }
            default -> sendMethodNotAllowed(response, collectionAllowHeader);
        }
    }

    private void handleResourceEndpoint(String method, String resourceId,
                                        HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        switch (method) {
            case "HEAD" -> tuskottProcessor.head(resourceId, request, response);
            case "PATCH" -> tuskottProcessor.patch(resourceId, request, response);
            case "DELETE" -> {
                if (extension.isEnableTermination()) {
                    tuskottProcessor.termination(resourceId, request, response);
                } else {
                    sendMethodNotAllowed(response, resourceAllowHeader);
                }
            }
            default -> sendMethodNotAllowed(response, resourceAllowHeader);
        }
    }

    private void sendMethodNotAllowed(HttpServletResponse response, String allowHeader) {
        response.setHeader("Allow", allowHeader);
        response.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
    }
}
