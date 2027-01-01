/*
 * Copyright © 2011-2015 the spray project <http://spray.io>
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package spray.util
package pimps

import scala.concurrent.duration._
import scala.concurrent.{Await, Future}

class PimpedFuture[+A](underlying: Future[A]) {

  def await(implicit timeout: Duration = 1.minute): A =
    Await.result(underlying, timeout)

  def ready(implicit timeout: Duration = 1.minute): Future[A] =
    Await.ready(underlying, timeout)

}
