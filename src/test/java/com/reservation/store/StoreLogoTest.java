package com.reservation.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;

import javax.imageio.ImageIO;

import com.reservation.ApiTestSupport;
import com.reservation.member.Role;
import jakarta.persistence.EntityManagerFactory;
import jakarta.servlet.http.Cookie;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

class StoreLogoTest extends ApiTestSupport {

    @Autowired StoreService storeService;
    @Autowired EntityManagerFactory entityManagerFactory;

    private Cookie owner;
    private long storeId;

    @BeforeEach
    void setUp() throws Exception {
        owner = signUpAndLogin("owner@test.com", Role.OWNER);
        storeId = createStore(owner);
    }

    @Test
    void a_logo_is_shown_to_everyone_and_cached_by_the_browser() throws Exception {
        byte[] logo = image("jpg", 40, 30);
        mockMvc.perform(get("/api/v1/stores/" + storeId)).andExpect(jsonPath("$.logoUrl").isEmpty());

        upload(owner, logo).andExpect(status().isNoContent());

        String url = storeService.get(storeId).logoUrl();
        mockMvc.perform(get(url)).andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_JPEG))
                .andExpect(content().bytes(logo))
                .andExpect(header().string("Cache-Control", allOf(containsString("max-age=31536000"), containsString("immutable"), containsString("private"))))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"));
        for (String page : new String[]{"/", "/stores", "/stores/" + storeId}) {
            mockMvc.perform(get(page)).andExpect(content().string(containsString(url)));
        }
        mockMvc.perform(get("/owner/stores/" + storeId).cookie(owner)).andExpect(content().string(containsString(url)));
    }

    // 주소가 그대로면 1년 동안 저장해 둔 옛 로고가 계속 보인다
    @Test
    void replacing_a_logo_changes_its_address() throws Exception {
        upload(owner, image("jpg", 40, 30));
        String before = storeService.get(storeId).logoUrl();

        upload(owner, image("jpg", 50, 50)).andExpect(status().isNoContent());

        String after = storeService.get(storeId).logoUrl();
        assertThat(after).isNotEqualTo(before);
        mockMvc.perform(get(before)).andExpect(status().isNotFound());
        assertThat(count()).isEqualTo(1);

        mockMvc.perform(delete("/api/v1/stores/" + storeId + "/logo").cookie(owner).with(csrf())).andExpect(status().isNoContent());
        assertThat(storeService.get(storeId).logoUrl()).isNull();
        mockMvc.perform(get(after)).andExpect(status().isNotFound());
        mockMvc.perform(get("/stores/" + storeId)).andExpect(content().string(not(containsString("/logo?v="))));
    }

    @Test
    void only_the_owner_of_the_store_can_change_its_logo() throws Exception {
        byte[] logo = image("jpg", 40, 30);
        upload(owner, logo);
        for (Cookie other : new Cookie[]{signUpAndLogin("other@test.com", Role.OWNER), signUpAndLogin("c@test.com", Role.CUSTOMER)}) {
            upload(other, logo).andExpect(status().isForbidden());
            mockMvc.perform(delete("/api/v1/stores/" + storeId + "/logo").cookie(other).with(csrf())).andExpect(status().isForbidden());
        }
        mockMvc.perform(put("/api/v1/stores/" + storeId + "/logo").with(csrf()).contentType(MediaType.IMAGE_JPEG).content(logo))
                .andExpect(status().isUnauthorized());
        assertThat(count()).isEqualTo(1);
    }

    // 남의 사이트처럼 쓰일 수 있는 파일(HTML, SVG)이나 휴대폰을 느리게 하는 큰 그림을 막는다
    @Test
    void anything_but_a_small_jpg_is_rejected() throws Exception {
        byte[] jpg = image("jpg", 40, 30);
        byte[][] wrong = {
                new byte[0],
                "<script>alert(1)</script>".getBytes(),
                image("png", 40, 30),
                Arrays.copyOf(jpg, 10), // 중간에 끊긴 파일
                image("jpg", 1001, 10),
                Arrays.copyOf(jpg, StoreService.MAX_LOGO_BYTES + 1)
        };
        for (byte[] file : wrong) {
            upload(owner, file).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("INVALID_INPUT"));
        }
        mockMvc.perform(put("/api/v1/stores/" + storeId + "/logo").cookie(owner).with(csrf()).contentType("image/svg+xml").content("<svg/>"))
                .andExpect(status().isUnsupportedMediaType());
        assertThat(count()).isZero();
    }

    @Test
    void the_largest_allowed_logo_fits_in_the_table() throws Exception {
        upload(owner, Arrays.copyOf(image("jpg", 1000, 1000), StoreService.MAX_LOGO_BYTES)).andExpect(status().isNoContent());
        assertThat(jdbcTemplate.queryForObject("SELECT LENGTH(content) FROM store_logos", Integer.class)).isEqualTo(StoreService.MAX_LOGO_BYTES);
    }

    // 가게마다 로고 번호를 따로 물으면(N+1) 목록이 길수록 느려진다
    @Test
    void the_list_does_not_ask_for_logos_store_by_store() throws Exception {
        upload(owner, image("jpg", 40, 30));
        long one = queriesForList();
        for (int i = 0; i < 4; i++) {
            storeId = createStore(owner);
            upload(owner, image("jpg", 40, 30));
        }
        assertThat(storeService.list("", PageRequest.of(0, 20))).hasSize(5).allSatisfy(store -> assertThat(store.logoUrl()).isNotNull());
        assertThat(queriesForList()).isEqualTo(one);
    }

    @Test
    void the_logo_goes_when_the_owner_leaves() throws Exception {
        upload(owner, image("jpg", 40, 30));
        mockMvc.perform(post("/api/v1/members/me/withdrawal").cookie(owner).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"password\":\"" + PASSWORD + "\"}")).andExpect(status().isNoContent());
        assertThat(count()).isZero();
    }

    private long queriesForList() {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        try {
            statistics.clear();
            storeService.list("", PageRequest.of(0, 20));
            return statistics.getPrepareStatementCount();
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    private ResultActions upload(Cookie member, byte[] file) throws Exception {
        return mockMvc.perform(put("/api/v1/stores/" + storeId + "/logo").cookie(member).with(csrf())
                .contentType(MediaType.IMAGE_JPEG).content(file));
    }

    private int count() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM store_logos", Integer.class);
    }

    private static byte[] image(String format, int width, int height) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertThat(ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), format, out)).isTrue();
        return out.toByteArray();
    }
}
