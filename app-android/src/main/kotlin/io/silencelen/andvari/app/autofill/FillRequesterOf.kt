package io.silencelen.andvari.app.autofill

import io.silencelen.andvari.core.app.FillRequester

/**
 * Who a fill unlock opened for [form] binds its one fill to: the package the system reported for the request
 * ([FormOf.appPackage], read from the structure's activity component) and the web domain of the field in focus
 * ([FormOf.focusedId], the system's own), looked up among the form's login and card fields. A blank domain, a field
 * with none, or a focus on no field of the form gives the package alone.
 */
internal fun <I> fillRequester(form: FormOf<I>): FillRequester {
    val focused = form.focusedId?.let { id -> (form.fields + form.ccFields).firstOrNull { it.id == id } }
    return FillRequester(form.appPackage, focused?.webDomain?.takeIf { it.isNotBlank() })
}
