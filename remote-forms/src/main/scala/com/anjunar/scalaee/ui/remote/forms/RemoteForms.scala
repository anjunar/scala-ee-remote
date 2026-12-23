package com.anjunar.scalaee.ui.remote.forms

import com.anjunar.scalaee.json.mapper.JsonMapper
import com.anjunar.scalaee.json.mapper.spi.AccessControl
import com.anjunar.scalaee.json.mapper.time.*
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.forms.FormMemory
import com.anjunar.scalaee.ui.remote.RemoteStates

/** `states`, and in them what a user has entered in a form over a model, of whatever depth, with the rows that were added to its lists
  * (docs/ARCHITECTURE.md 16.12):
  *
  * {{{
  * RemoteSettings.default.withStates(new RemoteForms(EncryptedStates.in(Path.of("data", "remote.key"))))
  * }}}
  *
  * @param mapper writes the models. The one that is given knows what Reflection describes; entities that refer to others need one that
  *               takes a reference as it is, without a database. It must not validate: what is half entered is not valid.
  */
final class RemoteForms(states: RemoteStates, mapper: JsonMapper = RemoteForms.mapper) extends RemoteStates {
  require(mapper.validator.isEmpty, "The mapper of the forms must not validate: what is entered in a form is not complete yet.")

  private val forms = new JsonForms(mapper)

  def close(state: String, user: Option[String]): String         = states.close(state, user)
  def open(closed: String, user: Option[String]): Option[String] = states.open(closed, user)

  override def provide(root: AbstractComponent): Unit = {
    states.provide(root)
    FormMemory.context.provide(forms)(using root)
  }
}

object RemoteForms {
  private def mapper: JsonMapper = JsonMapper.builder.access(AccessControl.permitAll).javaTime().build()
}
