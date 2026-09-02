package com.mangavision.app.model

import com.google.gson.annotations.SerializedName

data class MangaBubble(
    @SerializedName("id")
    val id: Int,
    @SerializedName("box_2d")
    val box2d: List<Int>, // [ymin, xmin, ymax, xmax] 0..1000
    @SerializedName("original")
    val original: String? = null,
    @SerializedName("translation")
    var translation: String
)

data class OcrRawBox(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val centerX: Float = (left + right) / 2f,
    val centerY: Float = (top + bottom) / 2f,
    val width: Int = right - left,
    val height: Int = bottom - top
)
