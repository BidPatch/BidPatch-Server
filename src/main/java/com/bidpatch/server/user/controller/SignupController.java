package com.bidpatch.server.user.controller;

import com.bidpatch.server.user.dto.UserResponse;
import com.bidpatch.server.user.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
class SignupController {
	private record SignupRequest(String name, String email, String password) {}

	private final UserService userService;

	SignupController(UserService userService) {
		this.userService = userService;
	}

	@PostMapping("/signup")
	@ResponseStatus(HttpStatus.CREATED)
	UserResponse signup(@RequestBody SignupRequest data, HttpServletRequest request) {
		return userService.signup(data.name(), data.email(), data.password(), request.getRemoteAddr());
	}
}
