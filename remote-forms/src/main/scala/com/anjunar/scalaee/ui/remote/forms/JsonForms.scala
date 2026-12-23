package com.anjunar.scalaee.ui.remote.forms

import com.anjunar.scalaee.json.Json
import com.anjunar.scalaee.json.mapper.{JsonMapper, MergeOptions, Tracked}
import com.anjunar.scalaee.property.resolution.LogicalProperty
import com.anjunar.scalaee.reflection.{Reflection, TypeToken}
import com.anjunar.scalaee.ui.forms.{FormDraft, FormField, FormMemory}

import java.util.concurrent.ConcurrentHashMap
import scala.collection.mutable

/** Writes what the user has entered in a form as JSON (docs/ARCHITECTURE.md 16.12): what the model was when the form got it,
  * and what differs since, both as the application's mapper writes them.
  *
  * Whether the model of the page that follows is still the one that the user changed is told by what it was then: every
  * value that both of them have must be equal. A field that a release has added or removed says nothing about that.
  */
private[forms] final class JsonForms(mapper: JsonMapper) extends FormMemory {
  private val reported = ConcurrentHashMap.newKeySet[Class[?]]

  def watch(model: AnyRef, token: TypeToken[?]): Option[FormDraft] =
    orReport(model)(Some(new JsonForms.Draft(mapper, mapper.track(model, token.tpe, null, null), token, orReport(model)(_)(None))))(None)

  /** A form works also where its model cannot be written: its entries are gone with the page then, and the log says so. */
  private def orReport[A](model: AnyRef)(does: => A)(otherwise: => A): A =
    try does
    catch {
      case error: RuntimeException =>
        if (reported.add(model.getClass))
          System.getLogger("com.anjunar.scalaee.ui.remote").log(
            System.Logger.Level.WARNING,
            s"What is entered in a form over ${model.getClass.getName} ends with its page: ${error.getMessage} RemoteForms takes a mapper that knows it."
          )
        otherwise
    }
}

private object JsonForms {
  private final val Before = "before"
  private final val New    = "new"
  private final val Now    = "now"

  private final class Draft(
      mapper: JsonMapper,
      tracked: Tracked[Any],
      token: TypeToken[?],
      orReport: (=> Option[String]) => Option[String]
  ) extends FormDraft {
    private val model = tracked.model.asInstanceOf[AnyRef]

    def entries(secrets: Iterable[Seq[FormField]]): Option[String] = orReport {
      val paths  = secrets.map(_.map(nameOf)).toSeq
      val before = without(tracked.baseline, paths)
      val now    = without(tracked.changes, paths)
      Option.when(!isNothing(before, now)) {
        Json.Obj(Before -> before, New -> Json.Bool(isNew), Now -> now).render
      }
    }

    def saved(): Unit   = tracked.reset()
    def discard(): Unit = { val _ = put(tracked.baseline) }

    def restore(text: String): FormDraft.Answer = {
      import FormDraft.Answer.*
      val saved = read(text)
      if (saved.isNew != isNew) Other
      else if (isNew) Restored(put(rebased(saved)))
      else if (isSame(saved.before, tracked.baseline)) Restored(put(saved.now))
      else if (!isSame(identity(saved.before), identity(tracked.baseline))) Other
      else if (hasAll(saved.now)) Known
      else Changed
    }

    def takeOver(text: String): Boolean = put(rebased(read(text)))

    // --- the model ------------------------------------------------------------------------------------------------------

    /** Whether nobody but this form knows the record: its identity is empty, or it is an entity of the ORM's that was never
      * saved, which has its identity from the beginning and another one in every page. What has no identity at all may be
      * anything.
      */
    private def isNew: Boolean =
      identityName.nonEmpty && (mapper.identityJson(model, token.tpe).isEmpty || version.exists(_ < 0))

    private def version: Option[Long] =
      Reflection.registry.forClass(model.getClass).flatMap(mapper.properties.resolve(_).property("version")).flatMap {
        case scalar: LogicalProperty.Scalar[AnyRef @unchecked] => Some(scalar.get(model))
        case plain: LogicalProperty.Plain[AnyRef @unchecked]   => Some(plain.get(model))
        case _                                                 => None
      }.collect { case version: Long => version }

    private def identityName: Option[String] = mapper.bindingOf(token.tpe).identity.map(_.name)

    private def identity(document: Json): Json = document match {
      case document: Json.Obj => Json.Obj(document.fields.filter((name, _) => identityName.contains(name))*)
      case other              => other
    }

    /** Writes a document into the model; `false` where something of it has no place. Where the whole is not possible, all
      * of its values are that are possible by themselves.
      */
    private def put(document: Json): Boolean = {
      val whole = prepare(document)
      if (whole.ok) {
        whole.apply()
        whole.notes.isEmpty
      } else {
        document match {
          case document: Json.Obj =>
            document.fields.foreach { field =>
              val one = prepare(Json.Obj(field))
              if (one.ok) { val _ = one.apply() }
            }
          case _ => ()
        }
        false
      }
    }

    private def prepare(document: Json) = mapper.prepare(document, model, token.tpe, null, MergeOptions.default)

    private def hasAll(document: Json): Boolean = {
      val change = prepare(document)
      change.ok && change.isEmpty
    }

    // --- documents ------------------------------------------------------------------------------------------------------

    private def nameOf(field: FormField): String =
      Reflection.registry.forClass(field.owner).fold(field.member)(mapper.memberNames.name(_, field.member))

    /** The names under which objects have their identity. The mapper may be the application's own, which knows generic
      * classes too, a page of a list; these have no form without their arguments.
      */
    private lazy val identityNames: Set[String] =
      mapper.boundClasses.filter(_.typeParameters.isEmpty).flatMap(described => mapper.bindingOf(described.tpe).identity.map(_.name)).toSet

    private def idOf(document: Json): Option[Json] = document match {
      case document: Json.Obj => document.fields.collectFirst { case (name, id) if identityNames(name) && id != Json.Null => id }
      case _                  => None
    }

    /** What the user changed, against the model as it is: with the identities of today where they are made anew for each
      * page, and with the lists of today.
      */
    private def rebased(saved: Saved): Json = {
      val names = mutable.Map.empty[Json, Json]
      if (saved.isNew) pair(saved.before, tracked.baseline, names)
      rebase(rename(saved.before, names), tracked.baseline, rename(saved.now, names))
    }

    /** Finds out which identity of the one document has which one in the other, where both have the same objects. */
    private def pair(before: Json, now: Json, names: mutable.Map[Json, Json]): Unit = (before, now) match {
      case (before: Json.Obj, now: Json.Obj) =>
        before.fields.foreach { (name, value) =>
          now.get(name).foreach { other =>
            // An object of nothing but an identity refers to another record.
            if (!identityNames(name)) pair(value, other, names) else if (before.size > 1) names.update(value, other)
          }
        }
      case (Json.Arr(before), Json.Arr(now)) => before.zip(now).foreach(pair(_, _, names))
      case _                                 => ()
    }

    private def rename(document: Json, names: mutable.Map[Json, Json]): Json =
      if (names.isEmpty) document
      else
        document match {
          case document: Json.Obj  =>
            Json.Obj(document.fields.map((name, value) => name -> (if (identityNames(name)) names.getOrElse(value, value) else rename(value, names)))*)
          case Json.Arr(elements)  => Json.Arr(elements.map(rename(_, names)))
          case other               => other
        }

    /** A changed list is in the document as a whole. Someone else may have added elements to it, which stay, or removed
      * some, which stay away.
      */
    private def rebase(before: Json, now: Json, changed: Json): Json = (before, now, changed) match {
      case (before: Json.Obj, now: Json.Obj, changed: Json.Obj) =>
        Json.Obj(changed.fields.map { (name, value) =>
          name -> (before.get(name), now.get(name)).match {
            case (Some(before), Some(now)) => rebase(before, now, value)
            case _                         => value
          }
        }*)
      case (Json.Arr(before), Json.Arr(now), Json.Arr(changed)) if (before ++ now).exists(idOf(_).nonEmpty) =>
        def byId(elements: Vector[Json]) = elements.flatMap(element => idOf(element).map(_ -> element)).toMap
        val (known, current) = (byId(before), byId(now))
        val mine = changed.flatMap { element =>
          idOf(element) match {
            case Some(id) if known.contains(id) => current.get(id).map(rebase(known(id), _, element))
            case _                              => Some(element)
          }
        }
        val added = now.filter(element => idOf(element).exists(id => !known.contains(id)))
        Json.Arr(mine ++ added.map(element => Json.Obj(element.asInstanceOf[Json.Obj].fields.filter((name, _) => identityNames(name))*)))
      case _ => changed
    }
  }

  private final class Saved(val before: Json, val isNew: Boolean, val now: Json)

  private def read(text: String): Saved = Json.parse(text) match {
    case saved: Json.Obj => new Saved(saved(Before), saved(New) == Json.True, saved(Now))
    case _               => throw new IllegalArgumentException("Entries of a form are an object.")
  }

  /** Whether every value that both have is equal. */
  private def isSame(one: Json, other: Json): Boolean = (one, other) match {
    case (one: Json.Obj, other: Json.Obj)  => one.fields.forall((name, value) => other.get(name).forall(isSame(value, _)))
    case (Json.Arr(some), Json.Arr(others)) => some.size == others.size && some.zip(others).forall(isSame(_, _))
    case _                                  => one == other
  }

  /** Whether a difference has only what says of what it is one. */
  private def isNothing(before: Json, difference: Json): Boolean = (before, difference) match {
    case (before: Json.Obj, difference: Json.Obj) => difference.fields.forall((name, value) => before.get(name).exists(isNothing(_, value)))
    case _                                        => before == difference
  }

  private def without(document: Json, paths: Seq[Seq[String]]): Json = paths.foldLeft(document)(withoutOne)

  private def withoutOne(document: Json, path: Seq[String]): Json = document match {
    case Json.Arr(elements)                    => Json.Arr(elements.map(withoutOne(_, path)))
    case document: Json.Obj if path.size == 1  => Json.Obj(document.fields.filter(_._1 != path.head)*)
    case document: Json.Obj if path.nonEmpty   =>
      Json.Obj(document.fields.map((name, value) => name -> (if (name == path.head) withoutOne(value, path.tail) else value))*)
    case other                                 => other
  }
}
