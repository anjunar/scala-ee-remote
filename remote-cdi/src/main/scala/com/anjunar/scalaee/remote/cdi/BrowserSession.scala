package com.anjunar.scalaee.remote.cdi

import com.anjunar.scalaee.cdi.context.{Initialized, SessionScoped, SessionState}
import com.anjunar.scalaee.cdi.event.Observes
import com.anjunar.scalaee.cdi.inject.Singleton

/** The state of the session context that is active, by which a page enters the session later. The container's integration
  * has it and tells it once, when the session begins.
  */
trait BrowserSession {
  def state: Option[SessionState]
  def begin(state: SessionState): Unit
}

@SessionScoped class BrowserSessionState extends BrowserSession {
  @volatile private var begun: Option[SessionState] = None

  def state: Option[SessionState]      = begun
  def begin(state: SessionState): Unit = begun = Some(state)
}

@Singleton class BrowserSessions {
  def began(@Observes @Initialized(classOf[SessionScoped]) state: SessionState, session: BrowserSession): Unit = session.begin(state)
}
