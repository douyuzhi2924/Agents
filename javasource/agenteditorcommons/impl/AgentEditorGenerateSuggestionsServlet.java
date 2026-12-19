package agenteditorcommons.impl;

import static java.util.Objects.requireNonNull;

import java.io.IOException;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import com.fasterxml.jackson.databind.JsonNode;
import com.mendix.core.Core;
import com.mendix.extensibility.CustomBlobDocumentInfo;
import com.mendix.systemwideinterfaces.core.IContext;

import agentcommons.impl.AgentImpl;
import agentcommons.proxies.Agent;
import genaicommons.proxies.DeployedModel;
import genaicommons.proxies.Request;
import genaicommons.proxies.Response;

/**
 * A development servlet registered at /dev/preview_agent_suggestions that derives
 * improvement suggestions from a completed evaluation run.
 *
 * Register it at app startup with:
 *   Core.addDevelopmentServlet("preview_agent_suggestions", new AgentEditorGenerateSuggestionsServlet())
 *
 * POST /dev/preview_agent_suggestions
 * Body: { "documentId": "<uuid>", "payload": "{...}" }
 *   payload fields:
 *     results: array of { name, verdict, reason? } — one entry per judged test case
 * Response: { "suggestions": ["...", "..."] }
 *
 * Receives name/verdict/reason per case — no response text. Uses the agent's own model.
 */
public class AgentEditorGenerateSuggestionsServlet extends AbstractAgentDevServlet {

    private static final long serialVersionUID = 1L;

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        resp.setContentType("application/json");
        resp.setCharacterEncoding("UTF-8");

        try (PrintWriter out = resp.getWriter()) {
            JsonNode requestJson = parseRequestBody(req);

            String documentId = AgentDocumentUtils.getTextOrNull(requestJson, "documentId");
            requireNonNull(documentId, "Missing required field: documentId");

            JsonNode payload = parsePayload(requestJson);

            JsonNode resultsNode = payload.get("results");
            if (resultsNode == null || !resultsNode.isArray() || resultsNode.size() == 0) {
                throw new IllegalArgumentException("Missing or empty 'results' array in payload.");
            }

            IContext context = Core.createSystemContext();

            CustomBlobDocumentInfo agentCustomDocument = findAgentDocument(documentId);
            Agent agent = findAgentObject(context, agentCustomDocument);
            DeployedModel deployedModel = AgentImpl.getDeployedModel(agent);
            requireNonNull(deployedModel, "Agent does not have a deployed model configured.");

            JsonNode agentContent = OBJECT_MAPPER.readTree(agentCustomDocument.content());
            String agentSystemPrompt = AgentDocumentUtils.getTextOrEmpty(agentContent, "systemPrompt");
            String agentUserPrompt = AgentDocumentUtils.getTextOrEmpty(agentContent, "userPrompt");
            String toolsContext = EvaluationUtils.buildToolsContext(agentContent, true);

            String userMessage = buildUserMessage(agentSystemPrompt, agentUserPrompt, toolsContext, resultsNode);

            Request request = new Request(context);
            request.setSystemPrompt(EvaluationPrompts.SUGGESTIONS_SYSTEM_PROMPT);

            Response response = genaicommons.proxies.microflows.Microflows.chatCompletions_WithoutHistory(
                    context, deployedModel, userMessage, null, request);

            if (response == null) {
                throw new IllegalStateException("Suggestions model call returned no response.");
            }

            LOGGER.debug("Suggestions response: " + response.getResponseText());

            List<String> suggestions = parseSuggestions(response.getResponseText());

            resp.setStatus(HttpServletResponse.SC_OK);
            out.write(OBJECT_MAPPER.writeValueAsString(java.util.Map.of("suggestions", suggestions)));

        } catch (Exception e) {
            writeErrorResponse(resp, e, "Suggestions action");
        }
    }

    private String buildUserMessage(String agentSystemPrompt, String agentUserPrompt,
            String toolsContext, JsonNode resultsNode) {
        StringBuilder sb = new StringBuilder();

        sb.append(String.format(EvaluationPrompts.AGENT_CONTEXT_TEMPLATE, agentSystemPrompt, agentUserPrompt));
        if (toolsContext != null && !toolsContext.isBlank()) {
            sb.append(toolsContext);
        }

        StringBuilder resultsText = new StringBuilder();
        for (int i = 0; i < resultsNode.size(); i++) {
            JsonNode result = resultsNode.get(i);
            String name = AgentDocumentUtils.getTextOrEmpty(result, "name");
            String verdict = AgentDocumentUtils.getTextOrEmpty(result, "verdict");
            String reason = AgentDocumentUtils.getTextOrNull(result, "reason");

            resultsText.append(i + 1).append(". [").append(verdict.toUpperCase()).append("] ").append(name);
            if (reason != null && !reason.isBlank()) {
                resultsText.append(" — ").append(reason);
            }
            resultsText.append("\n");
        }

        sb.append(String.format(EvaluationPrompts.SUGGESTIONS_USER_MESSAGE_TEMPLATE,
                resultsNode.size(), resultsText.toString().stripTrailing()));
        return sb.toString();
    }

    private List<String> parseSuggestions(String responseText) {
        try {
            String cleaned = responseText.strip();
            if (cleaned.startsWith("```")) {
                cleaned = cleaned.replaceAll("^```[a-zA-Z]*\\n?", "").replaceAll("\\n?```$", "").strip();
            }

            JsonNode parsed = OBJECT_MAPPER.readTree(cleaned);
            if (!parsed.isArray()) {
                LOGGER.warn("Suggestions response was not a JSON array. Raw: " + responseText);
                return List.of();
            }

            List<String> suggestions = new ArrayList<>();
            for (JsonNode item : parsed) {
                if (item.isTextual()) {
                    String text = item.asText().strip();
                    if (!text.isBlank()) {
                        suggestions.add(text);
                    }
                }
            }
            return suggestions;

        } catch (Exception e) {
            LOGGER.warn("Failed to parse suggestions response. Raw: " + responseText);
            return List.of();
        }
    }

}
