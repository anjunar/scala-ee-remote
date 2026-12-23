package com.anjunar.scalaee.remote.internal

import com.anjunar.scalaee.property.Subscription

/** What a component can say to whoever runs its page (`Remote.keepOpen`, `Remote.status`): the page itself, or the document
  * that is written before it.
  */
private[remote] trait PageHost {

  /** The page goes on although nobody uses it, until the subscription is closed. */
  def keepOpen(): Subscription

  /** Something is on its way that the page will show, until the subscription is closed. */
  def work(): Subscription

  /** What the server answers for the page, until the subscription is closed. */
  def status(code: Int): Subscription
}
