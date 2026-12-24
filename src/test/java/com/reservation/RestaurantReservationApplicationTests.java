package com.reservation;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.security.test.context.support.WithMockUser;

// 앱이 실제 MySQL·Redis로 뜨는지 확인. 컨텍스트가 뜨면 Flyway 마이그레이션과 엔티티-테이블 일치 검사(ddl-auto=validate)도 통과한 것.
// ApiTestSupport를 상속해 다른 API 테스트와 같은 Spring 컨텍스트(컨테이너)를 공유한다 → 테스트 시간 절약
class RestaurantReservationApplicationTests extends ApiTestSupport {

	@Test
	void health_shows_db_and_redis_up_without_login() throws Exception {
		mockMvc.perform(get("/health"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("UP"))
				.andExpect(jsonPath("$.components.db.status").value("UP"))
				.andExpect(jsonPath("$.components.redis.status").value("UP"));
	}

	// 지표는 밖으로 열지 않은 포트에만 있다. 로그인해도 손님이 쓰는 포트에서는 볼 수 없다
	@Test
	void metrics_are_not_served_on_the_customer_port() throws Exception {
		mockMvc.perform(get("/prometheus")).andExpect(status().isNotFound());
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
