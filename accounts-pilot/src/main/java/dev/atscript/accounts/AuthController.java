package dev.atscript.accounts;

import dev.atscript.auth.spring.AtAuthController;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
class AuthController extends AtAuthController {}
