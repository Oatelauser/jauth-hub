package io.github.oatelauser.jauthhub;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import org.springframework.core.annotation.Order;
import org.springframework.session.web.http.SessionRepositoryFilter;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(SessionRepositoryFilter.DEFAULT_ORDER + 1)
final class RestoredSessionGenerationFilter extends OncePerRequestFilter {

    private static final String GENERATION = RestoredSessionGenerationFilter.class.getName() + ".generation";

    private final String generation;

    RestoredSessionGenerationFilter(RestoreMaintenanceGate gate) {
        this.generation = gate.generation();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (generation == null) {
            chain.doFilter(request, response);
            return;
        }
        var previous = request.getSession(false);
        if (previous != null && !generation.equals(previous.getAttribute(GENERATION))) {
            // A Redis session can contain an unfinished anonymous upstream callback as well as a login.
            previous.invalidate();
        }
        chain.doFilter(new GenerationRequest(request, generation), response);
    }

    private static final class GenerationRequest extends HttpServletRequestWrapper {
        private final String generation;

        private GenerationRequest(HttpServletRequest request, String generation) {
            super(request);
            this.generation = generation;
        }

        @Override
        public HttpSession getSession() {
            return getSession(true);
        }

        @Override
        public HttpSession getSession(boolean create) {
            var session = super.getSession(create);
            if (session != null && !generation.equals(session.getAttribute(GENERATION))) {
                // Mark it before Spring Session saves the response or commits a redirect.
                session.setAttribute(GENERATION, generation);
            }
            return session;
        }
    }
}
