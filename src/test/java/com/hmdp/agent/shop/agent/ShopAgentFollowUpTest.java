package com.hmdp.agent.shop.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdp.agent.shop.agent.llm.ShopAgentLlmClient;
import com.hmdp.agent.shop.agent.llm.ShopAgentLlmMessage;
import com.hmdp.agent.shop.agent.llm.ShopAgentLlmToolCall;
import com.hmdp.agent.shop.agent.llm.ShopAgentLlmTurn;
import com.hmdp.agent.shop.api.ShopSearchRequest;
import com.hmdp.agent.shop.api.ShopSearchResult;
import com.hmdp.agent.shop.api.ShopSummary;
import com.hmdp.agent.shop.api.VoucherLookupResult;
import com.hmdp.agent.shop.api.VoucherOffer;
import com.hmdp.dto.UserDTO;
import com.hmdp.utils.UserHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Queue;

import static com.hmdp.agent.shop.agent.llm.ShopAgentLlmTurn.answer;
import static org.assertj.core.api.Assertions.assertThat;

class ShopAgentFollowUpTest {
    private static final String CHAT = "private-conversation";
    private static final ShopSummary EAST = new ShopSummary(701L, "东门茶餐厅", null, 70L, null, null);
    private static final ShopSummary WEST = new ShopSummary(702L, "西门茶餐厅", null, 90L, null, null);

    private final ShopAgentCalls calls = new ShopAgentCalls();
    private final Queue<ShopAgentLlmTurn> script = new ArrayDeque<>();
    private final List<List<ShopAgentLlmMessage>> prompts = new ArrayList<>();
    private final List<ShopSearchRequest> searches = new ArrayList<>();
    private final List<Long> lookups = new ArrayList<>();
    private LlmShopAgentEngine engine;

    @BeforeEach
    void startConversation() {
        login(987654321L);
        ShopAgentProperties properties = new ShopAgentProperties();
        ShopAgentLlmClient client = (messages, tools) -> {
            prompts.add(new ArrayList<>(messages));
            return script.remove();
        };
        ShopAgentToolRegistry registry = new ShopAgentToolRegistry(request -> {
            searches.add(request);
            List<ShopSummary> matches = new ArrayList<>();
            for (ShopSummary shop : Arrays.asList(EAST, WEST)) {
                if (shop.getAvgPrice() <= request.getMaxAvgPrice()) matches.add(shop);
            }
            return new ShopSearchResult(matches, null);
        }, request -> {
            lookups.add(request.getShopId());
            VoucherOffer voucher = new VoucherOffer(501L, request.getShopId(),
                    lookups.size() == 1 ? "午间券" : "晚间券", null, null,
                    4000L, 5000L, 0, null, null, null, 1000L);
            return new VoucherLookupResult(Collections.singletonList(voucher), null);
        }, request -> null, calls, properties);
        engine = new LlmShopAgentEngine(client, registry, calls, new InMemoryShopAgentConversationStore(properties),
                properties, new ObjectMapper());

        // The model chooses a different order from the search result.
        script.add(search(100));
        script.add(answer("{\"shopIds\":[702,701]}"));
        assertThat(ask("帮我找人均100元以内的茶餐厅，准备庆生").getRecommendations()).containsExactly(WEST, EAST);
        prompts.clear();
    }

    @AfterEach
    void tearDown() {
        UserHolder.removeUser();
        calls.close();
    }

    @Test
    void firstMeansFirstDisplayedShopAndOnlyTheSearchSnapshotCrossesTurns() {
        ShopAgentResponse response = askForVoucher();

        assertThat(response.getRecommendations()).containsExactly(WEST);
        assertThat(response.getAnswer()).contains("西门茶餐厅", "午间券");
        assertThat(searches).hasSize(1);
        assertThat(lookups).containsExactly(702L);
        List<ShopAgentLlmMessage> prompt = prompts.get(0);
        assertThat(prompt.toString()).doesNotContain("987654321", CHAT, "准备庆生");
        assertThat(prompt).anySatisfy(message -> {
            assertThat(message.getRole()).isEqualTo("user");
            assertThat(message.getContent()).contains("\"search\"", "\"shops\"")
                    .containsSubsequence("西门茶餐厅", "东门茶餐厅");
        });
    }

    @Test
    void repeatedVoucherQuestionFetchesCurrentOffersWithoutReplayingPastOffers() {
        assertThat(askForVoucher().getAnswer()).contains("午间券");
        prompts.clear();

        ShopAgentResponse response = askForVoucher();

        assertThat(prompts.get(0).toString()).doesNotContain("午间券");
        assertThat(response.getAnswer()).contains("晚间券").doesNotContain("午间券");
        assertThat(lookups).containsExactly(702L, 702L);
    }

    @Test
    void previousVoucherLookupCannotJustifyAnAnswerWithoutFreshEvidence() {
        assertThat(askForVoucher().getAnswer()).contains("午间券");
        script.add(answer("{\"shopIds\":[702]}"));

        ShopAgentResponse response = ask("第一家还有券吗？");

        assertThat(response.getErrorCode()).isEqualTo("UNVERIFIED_RESPONSE");
        assertThat(response.getAnswer()).doesNotContain("午间券");
        assertThat(lookups).containsExactly(702L);
    }

    @Test
    void sameConversationIdOnAnotherAccountHasNoSearchEvidence() {
        login(123456789L);

        assertClarificationWithoutContext();
        assertThat(lookups).isEmpty();
    }

    @Test
    void cheaperFollowUpUsesPreviousKeywordAndLowersTheBudget() {
        script.add(search(80));
        script.add(answer("{\"shopIds\":[701]}"));

        ShopAgentResponse response = ask("再便宜一点");

        assertThat(prompts.get(0).toString()).contains("茶餐厅", "\"maxAvgPrice\":100");
        assertThat(searches).containsExactly(new ShopSearchRequest("茶餐厅", 100, 3),
                new ShopSearchRequest("茶餐厅", 80, 3));
        assertThat(response.getRecommendations()).containsExactly(EAST);
        assertThat(response.getAnswer()).contains("东门茶餐厅").doesNotContain("西门茶餐厅");
    }

    @Test
    void rejectsStaleOrUnchangedSearchForCheaperFollowUp() {
        script.add(answer("{\"shopIds\":[702]}"));
        assertThat(ask("再便宜一点").getErrorCode()).isEqualTo("UNVERIFIED_RESPONSE");
        script.add(search(100));
        script.add(answer("{\"shopIds\":[701]}"));
        assertThat(ask("再便宜一点").getErrorCode()).isEqualTo("UNVERIFIED_RESPONSE");
    }

    @Test
    void rejectsSecondShopWhenAskedAboutFirst() {
        script.add(answer("{\"shopIds\":[701]}"));
        assertThat(ask("第一家叫什么？").getErrorCode()).isEqualTo("UNVERIFIED_RESPONSE");
    }

    @Test
    void emptySearchStopsImmediatelyAndClearsPreviousCandidates() {
        script.add(search(40));

        ShopAgentResponse response = ask("再便宜一点，人均40元以内");

        assertThat(prompts).hasSize(1);
        assertThat(response.getErrorCode()).isEqualTo("NO_RESULTS");
        assertThat(response.getRecommendations()).isEmpty();
        prompts.clear();
        assertClarificationWithoutContext();
    }

    private void assertClarificationWithoutContext() {
        script.add(answer("{\"action\":\"clarify\"}"));
        ShopAgentResponse response = ask("第一家有什么券？");
        assertThat(response.getErrorCode()).isEqualTo("NEEDS_CLARIFICATION");
        assertThat(response.getRecommendations()).isEmpty();
        assertThat(prompts.get(0).toString()).doesNotContain("西门茶餐厅", "东门茶餐厅", "准备庆生");
    }

    private ShopAgentResponse askForVoucher() {
        script.add(tool("list_vouchers", "{\"shopId\":702}"));
        script.add(answer("{\"shopIds\":[702]}"));
        return ask("第一家有什么券？");
    }

    private ShopAgentResponse ask(String message) {
        return engine.respond(new ShopAgentRequest(CHAT, message));
    }

    private static ShopAgentLlmTurn search(int budget) {
        return tool("search_shops", "{\"keyword\":\"茶餐厅\",\"maxAvgPrice\":" + budget + "}");
    }

    private static ShopAgentLlmTurn tool(String name, String arguments) {
        return new ShopAgentLlmTurn(null, Collections.singletonList(new ShopAgentLlmToolCall("call-1", name, arguments)));
    }

    private static void login(long id) {
        UserDTO user = new UserDTO();
        user.setId(id);
        UserHolder.saveUser(user);
    }
}
