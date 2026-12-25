package com.local.applocale;

interface ILocaleService {
    // Returns 0 on success, a negative AppLocale error code, or the
    // exit code of the underlying `cmd locale` invocation.
    // locale == "" means: clear the override, follow the system language.
    int setAppLocale(String pkg, String locale, int userId) = 1;

    // Shizuku convention: destroy() must use transaction code 16777114
    // so the server can stop the user-service process cleanly.
    void destroy() = 16777114;
}
