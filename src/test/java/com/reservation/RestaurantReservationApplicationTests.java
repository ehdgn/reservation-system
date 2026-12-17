package com.reservation;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

// 앱이 실제 MySQL·Redis로 뜨는지 확인. 컨텍스트가 뜨면 Flyway 마이그레이션과 엔티티-테이블 일치 검사(ddl-auto=validate)도 통과한 것
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class RestaurantReservationApplicationTests {

	@Autowired
	MockMvc mockMvc;

	@Test
	void health_shows_db_and_redis_up_without_login() throws Exception {
		mockMvc.perform(get("/health"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("UP"))
				.andExpect(jsonPath("$.components.db.status").value("UP"))
				.andExpect(jsonPath("$.components.redis.status").value("UP"));
	}

	// Spring MVC가 던지는 예외(없는 경로 등)도 500이 아닌 원래 상태 코드와 공통 에러 형식으로 응답해야 함
	@Test
	@WithMockUser
	void unknown_path_returns_404_in_error_format() throws Exception {
		mockMvc.perform(get("/no-such-path"))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.error.code").value("RESOURCE_NOT_FOUND"));
	}

}
