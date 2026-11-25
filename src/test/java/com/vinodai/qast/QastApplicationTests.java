package com.vinodai.qast;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"QAST_ADMIN_USERNAME=test-admin", "QAST_ADMIN_PASSWORD=test-password"})
class QastApplicationTests {

	@Test
	void contextLoads() {
	}

}
