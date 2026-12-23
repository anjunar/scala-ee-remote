package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.property.Property
import com.anjunar.scalaee.reflection.annotation.reflect
import com.anjunar.scalaee.validation.constraints.NotBlank

@reflect
final class Note {
  @NotBlank(message = "A title, please") val title: Property[String] = Property("")
  val body: Property[String]                                        = Property("first\nsecond")
  val kind: Property[String]                                        = Property("work")
  val done: Property[Boolean]                                       = Property(true)
}
