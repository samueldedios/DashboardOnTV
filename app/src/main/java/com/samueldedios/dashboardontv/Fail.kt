// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import java.io.IOException

/** Error con un código estable. La web lo muestra en el idioma de quien la usa. */
open class Fail(val code: String) : IOException(code)
