package dev.nate.uiagent.device

import dev.nate.uiagent.LogicalElement

data class TappedPart(val id: String?) {
    val isTheTappedItself: Boolean get() = id == null

    companion object {
        val ITSELF = TappedPart(null)
    }
}

class WhatWasTapped(val element: LogicalElement, val screenBeforeTheTap: List<LogicalElement>) {
    private val inside: List<LogicalElement> =
        generateSequence(listOf(element)) { parents -> parents.map { it.id }.let { ids -> screenBeforeTheTap.filter { it.parentId in ids } }.ifEmpty { null } }
            .drop(1)
            .flatten()
            .toList()

    fun partReadBy(reader: LogicalElement): TappedPart? {
        if (element.sharesAWordWith(reader)) return TappedPart.ITSELF
        val theOnePartReadingSo = inside.singleOrNull { it.sharesAWordWith(reader) } ?: return null
        return theOnePart(theOnePartReadingSo.resourceId)?.let { TappedPart(it.resourceId) }
    }

    fun wordsOf(part: TappedPart): Set<String>? {
        val read = if (part.isTheTappedItself) element else theOnePart(part.id)
        return read?.words?.toSet()?.ifEmpty { null }
    }

    private fun theOnePart(id: String?): LogicalElement? = id?.let { named -> inside.singleOrNull { it.resourceId == named } }

    private fun LogicalElement.sharesAWordWith(other: LogicalElement): Boolean = words.any { it in other.words }
}
