
// What the container specs add to the installer's LocalSettings.php.

// The port is chosen when the container starts, and a proxy of a spec has another one.
$wgServer = 'http://' . ( $_SERVER['HTTP_HOST'] ?? 'localhost' );

$wgEnableUploads = true;
$wgPasswordAttemptThrottle = [];
$wgRateLimits = [];
// No requests of the wiki to itself.
$wgJobRunRate = 0;

// Mail needs no confirmed address and goes to a file, one JSON object a line. An address that
// begins with "refused" is refused, as by a mail server.
$wgEnableEmail = true;
$wgEnableUserEmail = true;
$wgEmailAuthentication = false;
$wgHooks['UserMailerTransformMessage'][] =
	static function ( $to, $from, &$subject, &$headers, &$body, &$error ) {
		if ( str_starts_with( $to[0]->address, 'refused' ) ) {
			$error = 'refused by the test';
			return false;
		}
		return true;
	};
$wgHooks['AlternateUserMailer'][] = static function ( $headers, $to, $from, $subject, $body ) {
	$mail = [
		'to' => $to[0]->address,
		'from' => $from->address,
		'subject' => $subject,
		'body' => $body,
	];
	file_put_contents( '/var/www/data/mails', json_encode( $mail ) . "\n", FILE_APPEND | LOCK_EX );
	return false;
};
