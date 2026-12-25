---
outline: deep
---

# Sign-In with an aooth Server

A Java app can have its users sign in at an aooth server (`@aooth/auth-moost`): that server is an OpenID Connect provider, and the app is an ordinary client of it, by Spring Security alone. Passwords, second factors, invitations and recovery stay with aooth. (A Java app can also have [users of its own](/users/).) The roles come along in the ID token, for [role-based access control](/access/).

## On the aooth server

Register the Java app as [a service that uses your sign-in](https://aooth.moost.org/moost/authz-service-sso):

```ts
new RegisteredClientPolicy({
  clients: [{
    clientId: 'java-app',
    type: 'confidential',
    clientSecret: process.env.JAVA_APP_SECRET,
    redirectUris: ['https://java.example.com/login/oauth2/code/aooth'],
    scopes: ['openid', 'email', 'profile'],
    accessToken: true,
    tokenPolicy: { kind: 'java-app', ttl: 60_000 },
  }],
})
```

`accessToken: true` is needed although the app does not use that token: Spring Security refuses an answer without one. With the token one could do on the aooth server all that the user can: give it the short time of the sample, and never send it to the browser.

Put the roles into the token in the `OidcClaimsResolver`:

```ts
async resolveClaims(userId, scope) {
  const user = await users.getUser(userId)
  return { email: user.email, roles: user.roles }
}
```

## In the Spring Boot app

```kotlin
implementation("org.springframework.boot:spring-boot-starter-security-oauth2-client")
```

```yaml
spring.security.oauth2.client:
  registration.aooth:
    client-id: java-app
    client-secret: ${JAVA_APP_SECRET}
    scope: openid, email
  provider.aooth:
    issuer-uri: https://main.example.com/auth
```

The issuer is the origin of the aooth server with the path of its `AuthorizeController`. Spring reads everything else from there when the app starts, so the aooth server has to be running by then.

```java
@Bean
SecurityFilterChain security(HttpSecurity http) throws Exception {
  return http.authorizeHttpRequests(all -> all.anyRequest().authenticated())
      .oauth2Login(login -> {})
      .build();
}

/** The roles in the token are those of the user. */
@Bean
GrantedAuthoritiesMapper roles() {
  return given -> {
    Set<GrantedAuthority> out = new HashSet<>(given);
    for (GrantedAuthority one : given) {
      if (one instanceof OidcUserAuthority user && user.getIdToken().hasClaim("roles")) {
        user.getIdToken().getClaimAsStringList("roles")
            .forEach(role -> out.add(new SimpleGrantedAuthority("ROLE_" + role)));
      }
    }
    return out;
  };
}
```

So far tables can be read, but not written: the app also has to [let the tables write](/access/#let-the-tables-write).

## What to know

- The name of the user is `sub`, the id of the aooth user. With `CurrentSubject.in(new UserTable<>(…))` the table is searched by that id, and roles in the token are not needed.
- Roles from the token are those at the time of signing in, until the session of the Java app ends. With a `UserTable` a change counts at the next request.
- Signing out, or blocking a user, at the aooth server does not end the session of the Java app. Keep that session short, or use a `UserTable`.
- Any other OpenID Connect provider works the same way; only the name of the claim with the roles differs.

## See also

- [Access control](/access/)
- [Setup of a Spring Boot app](/guide/setup)
