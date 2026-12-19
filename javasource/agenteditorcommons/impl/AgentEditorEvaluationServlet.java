package agenteditorcommons.impl;

import static java.util.Objects.requireNonNull;

import java.io.IOException;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
 * A development servlet registered at /dev/preview_agent_evaluate that judges
 * a batch of test case responses produced by the agent.
 *
 * Register it at app startup with:
 *   Core.addDevelopmentServlet("preview_agent_evaluate", new AgentEditorEvaluationServlet())
 *
 * POST /dev/preview_agent_evaluate
 * Body: { "documentId": "<uuid>", "payload": "{...}" }
 *   payload fields:
 *     testCases: array of { name, description?, variables, responseText, toolsCalled: [{name, description, input?}] }
 *     evaluationInstructions: optional string — user-supplied additional criteria
 * Response: { "results": [{ "testCaseName": "...", "verdict": "pass"|"fail", "reason": "..." }] }
 *
 * The judge uses the agent's own deployed model. Unparseable output is retried once.
 * If still unparseable after retry, an error response is returned.
 */
public class AgentEditorEvaluationServlet extends AbstractAgentDevServlet {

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

            JsonNode testCasesNode = payload.get("testCases");
            if (testCasesNode == null || !testCasesNode.isArray() || testCasesNode.size() == 0) {
                throw new IllegalArgumentException("Missing or empty 'testCases' array in payload.");
            }

            String evaluationInstructions = AgentDocumentUtils.getTextOrNull(payload, "evaluationInstructions");

            IContext context = Core.createSystemContext();

            CustomBlobDocumentInfo agentCustomDocument = findAgentDocument(documentId);
            Agent agent = findAgentObject(context, agentCustomDocument);
            DeployedModel deployedModel = AgentImpl.getDeployedModel(agent);
            requireNonNull(deployedModel, "Agent does not have a deployed model configured.");

            JsonNode agentContent = OBJECT_MAPPER.readTree(agentCustomDocument.content());
            String agentSystemPrompt = AgentDocumentUtils.getTextOrEmpty(agentContent, "systemPrompt");
            String agentUserPrompt = AgentDocumentUtils.getTextOrEmpty(agentContent, "userPrompt");
            String toolsContext = EvaluationUtils.buildToolsContext(agentContent, true);

            String userMessage = buildUserMessage(
                    agentSystemPrompt, agentUserPrompt, toolsContext,
                    evaluationInstructions, testCasesNode);

            Request request = new Request(context);
            request.setSystemPrompt(EvaluationPrompts.EVALUATION_SYSTEM_PROMPT);

            List<Map<String, Object>> results = judgeWithRetry(
                    context, deployedModel, request, userMessage, testCasesNode);

            resp.setStatus(HttpServletResponse.SC_OK);
            out.write(OBJECT_MAPPER.writeValueAsString(Map.of("results", results)));

        } catch (Exception e) {
            writeErrorResponse(resp, e, "Evaluate action");
        }
    }

    /**
     * Calls the judge model and retries once if the output cannot be parsed.
     * A failed second attempt throws, which surfaces as a 500 error to the caller.
     */
    private List<Map<String, Object>> judgeWithRetry(
            IContext context, DeployedModel deployedModel, Request request,
            String userMessage, JsonNode testCasesNode) throws Exception {

        String responseText = callModel(context, deployedModel, request, userMessage);
        List<Map<String, Object>> results = tryParseVerdicts(responseText, testCasesNode);
        if (results != null) {
            return results;
        }

        LOGGER.warn("Judge returned unparseable output on first attempt — retrying once. Raw output: " + responseText);

        Request retryRequest = new Request(context);
        retryRequest.setSystemPrompt(EvaluationPrompts.EVALUATION_SYSTEM_PROMPT);
        String retryResponse = callModel(context, deployedModel, retryRequest, userMessage);
        results = tryParseVerdicts(retryResponse, testCasesNode);
        if (results != null) {
            return results;
        }

        LOGGER.error("Judge returned unparseable output after retry. Raw output: " + retryResponse);
        throw new IllegalStateException("Judge returned unparseable output after retry. Check the runtime logs.");
    }

    private String callModel(IContext context, DeployedModel deployedModel,
            Request request, String userMessage) {
        Response response = genaicommons.proxies.microflows.Microflows.chatCompletions_WithoutHistory(
                context, deployedModel, userMessage, null, request);
        if (response == null) {
            throw new IllegalStateException("Judge model call returned no response.");
        }
        LOGGER.debug("Judge response: " + response.getResponseText());
        return response.getResponseText();
    }

    /**
     * Attempts to parse the model's output as a JSON array of verdicts.
     * Returns null if parsing fails or the structure is invalid.
     * Raw output is never surfaced to the caller.
     */
    private List<Map<String, Object>> tryParseVerdicts(String responseText, JsonNode testCasesNode) {
        try {
            String cleaned = responseText.strip();
            if (cleaned.startsWith("```")) {
                cleaned = cleaned.replaceAll("^```[a-zA-Z]*\\n?", "").replaceAll("\\n?```$", "").strip();
            }

            JsonNode parsed = OBJECT_MAPPER.readTree(cleaned);
            if (!parsed.isArray()) {
                return null;
            }

            List<Map<String, Object>> results = new ArrayList<>();
            for (JsonNode item : parsed) {
                if (!item.isObject()) {
                    continue;
                }
                String testCaseName = AgentDocumentUtils.getTextOrNull(item, "testCaseName");
                String verdict = AgentDocumentUtils.getTextOrNull(item, "verdict");
                String reason = AgentDocumentUtils.getTextOrNull(item, "reason");

                if (testCaseName == null || verdict == null) {
                    return null;
                }
                if (!"pass".equals(verdict) && !"fail".equals(verdict)) {
                    return null;
                }

                Map<String, Object> result = new HashMap<>();
                result.put("testCaseName", testCaseName);
                result.put("verdict", verdict);
                result.put("reason", reason != null ? reason : "");
                results.add(result);
            }

            return results.isEmpty() ? null : results;

        } catch (Exception e) {
            return null;
        }
    }

    private String buildUserMessage(String agentSystemPrompt, String agentUserPrompt,
            String toolsContext, String evaluationInstructions, JsonNode testCasesNode) {
        StringBuilder sb = new StringBuilder();

        // 1. Agent context
        sb.append(String.format(EvaluationPrompts.AGENT_CONTEXT_TEMPLATE, agentSystemPrompt, agentUserPrompt));
        if (toolsContext != null && !toolsContext.isBlank()) {
            sb.append(toolsContext);
        }

        // 2. User-supplied evaluation instructions — BEFORE built-in criteria
        if (evaluationInstructions != null && !evaluationInstructions.isBlank()) {
            sb.append(String.format(EvaluationPrompts.EVALUATION_USER_CRITERIA_BLOCK, evaluationInstructions));
        }

        // 3. Built-in evaluation rules
        sb.append(EvaluationPrompts.EVALUATION_RULES);

        // 4. Test cases
        sb.append("TEST CASES\n");
        sb.append("==========\n");
        for (int i = 0; i < testCasesNode.size(); i++) {
            JsonNode tc = testCasesNode.get(i);
            sb.append("Test case ").append(i + 1).append(":\n");
            sb.append("  Name: ").append(AgentDocumentUtils.getTextOrEmpty(tc, "name")).append("\n");

            String description = AgentDocumentUtils.getTextOrNull(tc, "description");
            if (description != null && !description.isBlank()) {
                sb.append("  Description (tester's intent): ").append(description).append("\n");
            }

            JsonNode variables = tc.get("variables");
            if (variables != null && variables.isObject() && variables.size() > 0) {
                sb.append("  Variables:\n");
                variables.properties().forEach(entry ->
                        sb.append("    ").append(entry.getKey()).append(": ").append(entry.getValue().asText()).append("\n"));
            }

            sb.append("  Agent response: ").append(AgentDocumentUtils.getTextOrEmpty(tc, "responseText")).append("\n");

            JsonNode toolsCalled = tc.get("toolsCalled");
            if (toolsCalled != null && toolsCalled.isArray() && toolsCalled.size() > 0) {
                sb.append("  Tools called:\n");
                for (JsonNode tool : toolsCalled) {
                    sb.append("    - ").append(AgentDocumentUtils.getTextOrEmpty(tool, "name"));
                    String toolDesc = AgentDocumentUtils.getTextOrNull(tool, "description");
                    if (toolDesc != null && !toolDesc.isBlank()) {
                        sb.append(" (").append(toolDesc).append(")");
                    }
                    String toolInput = AgentDocumentUtils.getTextOrNull(tool, "input");
                    if (toolInput != null && !toolInput.isBlank()) {
                        sb.append("\n      Input: ").append(toolInput);
                    }
                    sb.append("\n");
                }
            }
            sb.append("\n");
        }

        // 5. Output contract — LAST, so it cannot be displaced by any prior block
        sb.append(EvaluationPrompts.EVALUATION_OUTPUT_CONTRACT);

        return sb.toString();
    }

}
