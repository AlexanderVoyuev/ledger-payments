<#--
  A new password always ends every other sign-in (docs/specs/sign-in.md Q17). Keycloak's own template has a box here,
  "Sign out from other devices", that is empty by default. Compare the two when Keycloak gets a new version.
-->
<#macro logoutOtherSessions>
    <p>This signs you out on all other devices.</p>
    <input type="hidden" name="logout-sessions" value="on">
</#macro>
