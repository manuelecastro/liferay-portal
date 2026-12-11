/**
 * SPDX-FileCopyrightText: (c) 2026 Liferay, Inc. https://liferay.com
 * SPDX-License-Identifier: LGPL-2.1-or-later OR LicenseRef-Liferay-DXP-EULA-2.0.0-2023-06
 */

package com.liferay.portal.security.fips.internal.osgi.commands;

import com.liferay.osgi.util.osgi.commands.OSGiCommands;
import com.liferay.petra.string.StringBundler;
import com.liferay.petra.string.StringPool;
import com.liferay.portal.kernel.log.Log;
import com.liferay.portal.kernel.log.LogFactoryUtil;
import com.liferay.portal.kernel.security.fips.FIPSModeValidationException;
import com.liferay.portal.kernel.security.fips.FIPSModeValidator;
import com.liferay.portal.kernel.service.CompanyLocalService;
import com.liferay.portal.kernel.service.PasswordTrackerLocalService;
import com.liferay.portal.kernel.service.UserLocalService;
import com.liferay.portal.kernel.util.PropsKeys;
import com.liferay.portal.kernel.util.PropsUtil;
import com.liferay.portal.kernel.util.StringUtil;
import com.liferay.portal.kernel.util.Time;
import com.liferay.portal.security.fips.internal.security.pwd.PlaintextPasswordHasher;

import java.util.ArrayList;
import java.util.List;

import org.apache.felix.service.command.Descriptor;

import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * @author Jorge García Jiménez
 */
@Component(
	property = {
		"osgi.command.function=check",
		"osgi.command.function=hashPlaintextPasswords",
		"osgi.command.scope=fips"
	},
	service = OSGiCommands.class
)
public class FIPSOSGiCommands implements OSGiCommands {

	@Descriptor("List FIPS boot blockers")
	public String check() {
		StringBundler sb = new StringBundler(4);

		try {
			FIPSModeValidator.validatePortalConfiguration();

			sb.append("No FIPS boot blockers were found");
		}
		catch (FIPSModeValidationException fipsModeValidationException) {
			sb.append(fipsModeValidationException.getMessage());
		}

		sb.append("\nThe JVM's security providers, SecureRandom provider, ");
		sb.append("and TLS and certificate revocation properties are checked ");
		sb.append("only when FIPS mode boots");

		return sb.toString();
	}

	@Descriptor("Hash plaintext passwords with the configured algorithm")
	public String hashPlaintextPasswords() {
		return _hashPlaintextPasswords(Long.MAX_VALUE);
	}

	@Descriptor(
		"Hash plaintext passwords with the configured algorithm for at most " +
			"the given minutes, and run it again to continue"
	)
	public String hashPlaintextPasswords(int minutes) {
		return _hashPlaintextPasswords(
			System.currentTimeMillis() + (minutes * Time.MINUTE));
	}

	private String _hashPlaintextPasswords(long endTime) {
		try {
			FIPSModeValidator.validatePasswordsEncryptionAlgorithm(
				PropsUtil.get(PropsKeys.PASSWORDS_ENCRYPTION_ALGORITHM));
		}
		catch (SecurityException securityException) {
			return securityException.getMessage();
		}

		PlaintextPasswordHasher plaintextPasswordHasher =
			new PlaintextPasswordHasher(
				_passwordTrackerLocalService, _userLocalService);

		List<String> messages = new ArrayList<>();

		_companyLocalService.forEachCompanyId(
			companyId -> {
				String message = StringPool.BLANK;

				try {
					plaintextPasswordHasher.hashPlaintextPasswords(
						companyId, endTime);
				}
				catch (Throwable throwable) {
					_log.error(throwable);

					message = "Unable to hash every plaintext password. ";
				}

				messages.add(
					StringBundler.concat(
						"Company ", companyId, ": ", message,
						plaintextPasswordHasher.getPlaintextPasswordsCount(
							companyId),
						" plaintext passwords left"));
			});

		return StringUtil.merge(messages, StringPool.NEW_LINE);
	}

	private static final Log _log = LogFactoryUtil.getLog(
		FIPSOSGiCommands.class);

	@Reference
	private CompanyLocalService _companyLocalService;

	@Reference
	private PasswordTrackerLocalService _passwordTrackerLocalService;

	@Reference
	private UserLocalService _userLocalService;

}